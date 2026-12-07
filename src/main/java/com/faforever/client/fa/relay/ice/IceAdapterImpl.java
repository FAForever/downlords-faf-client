package com.faforever.client.fa.relay.ice;

import com.faforever.client.api.TokenRetriever;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.GameFullNotifier;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsUtils;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.Preferences;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.util.JavaUtil;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.ConnectToPeerGpgCommand;
import com.faforever.commons.lobby.DisconnectFromPeerGpgCommand;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.HostGameGpgCommand;
import com.faforever.commons.lobby.IceMsgGpgCommand;
import com.faforever.commons.lobby.JoinGameGpgCommand;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static java.util.Arrays.asList;

@Component
@Lazy
@Slf4j
@RequiredArgsConstructor
public class IceAdapterImpl implements IceAdapter, InitializingBean, DisposableBean {

  private static final int CONNECTION_ATTEMPTS = 50;
  private static final int CONNECTION_ATTEMPT_DELAY_MILLIS = 250;
  private static final String ICE_ADAPTER_MAIN_CLASS = "com.faforever.iceadapter.IceAdapter";
  private static final int AOT_TRAINING_TIMEOUT_SECONDS = 120;
  private static final int AOT_TRAINING_GAME_ID = 0;
  /** Nothing listens here, so the training run does not register a fake game with the real telemetry server. */
  private static final String AOT_TRAINING_TELEMETRY_SERVER = "ws://localhost:1";

  private static final Logger advancedLogger = LoggerFactory.getLogger("faf-ice-adapter-advanced");

  private final OperatingSystem operatingSystem;
  private final PlayerService playerService;
  private final FafServerAccessor fafServerAccessor;
  private final IceServerMapper iceServerMapper;
  private final Preferences preferences;
  private final ForgedAlliancePrefs forgedAlliancePrefs;
  private final TokenRetriever tokenRetriever;
  private final ObjectFactory<IceAdapterCallbacks> iceAdapterCallbacksFactory;
  @Lazy
  private final GameFullNotifier gameFullNotifier;
  private final ClientProperties clientProperties;
  private final IceService iceService;

  private final IceAdapterApi iceAdapterProxy = newIceAdapterProxy();
  /** AOT caches whose training run failed in this session, so a failing training run does not delay every launch. */
  private final Set<Path> failedAotCaches = ConcurrentHashMap.newKeySet();
  private GameType gameType;
  private volatile JsonRpcPeer peer;

  @Override
  public void afterPropertiesSet() {
    fafServerAccessor.getEvents(JoinGameGpgCommand.class)
                     .doOnNext(message -> iceAdapterProxy.joinGame(message.getUsername(), message.getPeerUid()))
                     .doOnError(throwable -> log.warn("Unable to join game", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(HostGameGpgCommand.class)
                     .doOnNext(message -> iceAdapterProxy.hostGame(message.getMap()))
                     .doOnError(throwable -> log.warn("Unable to host game", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(ConnectToPeerGpgCommand.class)
                     .doOnNext(message -> iceAdapterProxy.connectToPeer(message.getUsername(), message.getPeerUid(),
                                                                        message.isOffer()))
                     .doOnError(throwable -> log.warn("Unable to connect to peer", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(GameLaunchResponse.class)
                     .doOnNext(this::updateGameTypeFromGameInfo)
                     .doOnError(throwable -> log.warn("Unable to update game type", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(DisconnectFromPeerGpgCommand.class)
                     .doOnNext(message -> iceAdapterProxy.disconnectFromPeer(message.getUid()))
                     .doOnError(throwable -> log.warn("Unable to disconnect from peer", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(IceMsgGpgCommand.class)
                     .doOnNext(message -> iceAdapterProxy.iceMsg(message.getSender(), message.getRecord()))
                     .doOnError(throwable -> log.warn("Unable to ice msg", throwable))
                     .retry()
                     .subscribe();
  }

  @Override
  public void onIceAdapterStateChanged(String newState) {
    if ("Disconnected".equals(newState)) {
      stop();
    }
  }

  @Override
  public void onGpgGameMessage(GpgGameOutboundMessage message) {
    String command = message.getCommand();

    if (command.equals("GameFull")) {
      gameFullNotifier.onGameFull();
      return;
    }

    fafServerAccessor.sendGpgMessage(message);
  }

  @Override
  public CompletableFuture<Integer> start(int gameId, boolean forceRelay) {
    return iceService.getNewestIceAdapter(forgedAlliancePrefs.isUseIceAdapterPreRelease())
                     .toFuture()
                     .thenApplyAsync(iceAdapterJar -> {
                       Path workDirectory = getWorkDirectory();
                       Path aotCache = ensureAotCache(iceAdapterJar, workDirectory);

                       int[] ports = findFreePorts();
                       int adapterPort = ports[0];
                       int gpgPort = ports[1];

                       List<String> cmd = buildCommand(iceAdapterJar, aotCache, adapterPort, gpgPort, gameId,
                                                       forceRelay);
                       try {
                         startIceAdapterProcess(workDirectory, cmd);
                       } catch (IOException e) {
                         throw new CompletionException(e);
                       }

                       initializeIceAdapterConnection(adapterPort);

                       return gpgPort;
                     });
  }

  private static Path getWorkDirectory() {
    return Path.of(System.getProperty("nativeDir", "lib")).toAbsolutePath();
  }

  /** Returns two open ports, the first for the RPC server and the second for the GPGNet server. */
  private static int[] findFreePorts() {
    try (
        ServerSocket adapterTestSocket = new ServerSocket(0); ServerSocket gpgTestSocket = new ServerSocket(0)
    ) {
      return new int[]{adapterTestSocket.getLocalPort(), gpgTestSocket.getLocalPort()};
    } catch (IOException exception) {
      throw new CompletionException("Unable to find open port for ICE and GPG", exception);
    }
  }

  /**
   * Returns the AOT cache for the given ICE adapter jar, creating it with a training run first if it does not exist
   * yet. Returns {@code null} if no cache is available, in which case the ICE adapter is launched without one.
   */
  @VisibleForTesting
  synchronized Path ensureAotCache(Path iceAdapterJar, Path workDirectory) {
    Path aotCache = iceService.getAotCachePath(iceAdapterJar);
    if (Files.isRegularFile(aotCache)) {
      return aotCache;
    }

    if (failedAotCaches.contains(aotCache)) {
      return null;
    }

    try {
      runAotTraining(iceAdapterJar, aotCache, workDirectory);
      iceService.deleteStaleAotCaches(aotCache);
      return aotCache;
    } catch (IOException e) {
      log.warn("Could not create ICE adapter AOT cache `{}`, launching without it", aotCache, e);
      failedAotCaches.add(aotCache);
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      log.warn("Interrupted while creating ICE adapter AOT cache `{}`, launching without it", aotCache, e);
      return null;
    }
  }

  /**
   * Launches the ICE adapter as a training run that records an AOT cache. The run goes as far as connecting to the RPC
   * port, as done before launching a game, then tells the adapter to quit. The JVM writes the cache when it exits.
   */
  private void runAotTraining(Path iceAdapterJar, Path aotCache,
                              Path workDirectory) throws IOException, InterruptedException {
    log.info("Creating ICE adapter AOT cache `{}`", aotCache);
    // The JVM writes to a temporary file which is only moved into place once complete, so a partial cache is never used
    String aotCacheFileName = aotCache.getFileName().toString();
    Path trainingOutput = aotCache.resolveSibling(
        aotCacheFileName.substring(0, aotCacheFileName.length() - ".aot".length()) + "-training.aot");
    Files.createDirectories(aotCache.getParent());
    Files.deleteIfExists(trainingOutput);

    int[] ports = findFreePorts();
    int adapterPort = ports[0];
    int gpgPort = ports[1];

    List<String> cmd = buildTrainingCommand(iceAdapterJar, trainingOutput, adapterPort, gpgPort);
    ProcessBuilder processBuilder = new ProcessBuilder();
    processBuilder.directory(workDirectory.toFile());
    processBuilder.command(cmd);
    processBuilder.environment()
                  .put("LOG_DIR", operatingSystem.getLoggingDirectory()
                                                 .resolve("iceAdapterLogs")
                                                 .resolve("aotTraining")
                                                 .toAbsolutePath()
                                                 .toString());

    log.debug("Starting ICE adapter AOT training run with command: {}", cmd);
    Process process = processBuilder.start();
    OsUtils.gobbleLines(process.getInputStream(), msg -> log.debug("ICE adapter AOT training: {}", msg));
    OsUtils.gobbleLines(process.getErrorStream(), msg -> log.debug("ICE adapter AOT training: {}", msg));

    try {
      // Calls from the training adapter must not reach the real callbacks, so a handler without methods is used
      JsonRpcPeer trainingPeer = connectToIceAdapter(adapterPort, new Object(), process);
      if (trainingPeer == null) {
        throw new IOException("Could not connect to the ICE adapter AOT training run");
      }

      try (trainingPeer) {
        trainingPeer.sendRequest("setLobbyInitMode", List.of("normal"), void.class)
                    .get(AOT_TRAINING_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // The adapter may exit before answering, so the result is irrelevant
        trainingPeer.sendRequest("quit", List.of(), void.class).exceptionally(_ -> null);

        // Writing the cache happens on exit and can take a while
        if (!process.waitFor(AOT_TRAINING_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
          throw new IOException("ICE adapter AOT training run did not exit in time");
        }
      } catch (ExecutionException | TimeoutException e) {
        throw new IOException("ICE adapter AOT training run did not respond", e);
      }

      if (process.exitValue() != 0) {
        throw new IOException("ICE adapter AOT training run exited with code " + process.exitValue());
      }
      if (!Files.isRegularFile(trainingOutput) || Files.size(trainingOutput) == 0) {
        throw new IOException("ICE adapter AOT training run did not write a cache");
      }

      Files.move(trainingOutput, aotCache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      log.info("Created ICE adapter AOT cache `{}`", aotCache);
    } finally {
      if (process.isAlive()) {
        process.destroyForcibly();
      }
      Files.deleteIfExists(trainingOutput);
    }
  }

  private void startIceAdapterProcess(Path workDirectory, List<String> cmd) throws IOException {
    ProcessBuilder processBuilder = new ProcessBuilder();
    processBuilder.directory(workDirectory.toFile());
    processBuilder.command(cmd);
    processBuilder.environment()
        .put("LOG_DIR", operatingSystem.getLoggingDirectory().resolve("iceAdapterLogs").toAbsolutePath().toString());

    log.info("Starting ICE adapter with command: {}", cmd);
    boolean advancedIceLogEnabled = preferences.isAdvancedIceLogEnabled();
    if (advancedIceLogEnabled) {
      advancedLogger.info("\n\n");
    }

    Process process = processBuilder.start();
    process.onExit().thenAccept(finished -> {
      int exitCode = finished.exitValue();
      if (exitCode == 0) {
        log.info("ICE adapter terminated normally");
      } else {
        log.warn("ICE adapter terminated with exit code: {}", exitCode);
      }
    });
    OsUtils.gobbleLines(process.getInputStream(), msg -> {
      if (advancedIceLogEnabled) {
        advancedLogger.info(msg);
      }
    });
    OsUtils.gobbleLines(process.getErrorStream(), msg -> {
      if (advancedIceLogEnabled) {
        advancedLogger.error(msg);
      }
    });
  }

  @VisibleForTesting
  void initializeIceAdapterConnection(int adapterPort) {
    JsonRpcPeer connectedPeer = connectToIceAdapter(adapterPort, iceAdapterCallbacksFactory.getObject(), null);
    if (connectedPeer != null) {
      peer = connectedPeer;
      setLobbyInitMode();
    }
  }

  /**
   * Connects to the RPC port of an ICE adapter, retrying while it starts up. Gives up early if the given process (when
   * not {@code null}) exits. Returns {@code null} if no connection could be established.
   */
  private JsonRpcPeer connectToIceAdapter(int adapterPort, Object handler, Process process) {
    for (int attempt = 0; attempt < CONNECTION_ATTEMPTS; attempt++) {
      if (process != null && !process.isAlive()) {
        log.warn("ICE adapter exited before a connection could be established");
        return null;
      }

      try {
        return JsonRpcPeer.connect("localhost", adapterPort, handler);
      } catch (IOException e) {
        log.warn("Could not connect to ICE adapter (attempt {}/{})", attempt + 1, CONNECTION_ATTEMPTS);
      }

      // Wait as the socket fails too fast on unix/linux not giving the adapter enough time to start
      try {
        Thread.sleep(CONNECTION_ATTEMPT_DELAY_MILLIS);
      } catch (InterruptedException e) {
        log.warn("Error while waiting for ice adapter", e);
        Thread.currentThread().interrupt();
        return null;
      }
    }
    return null;
  }

  @VisibleForTesting
  List<String> buildCommand(Path iceAdapterJar, Path aotCache, int adapterPort, int gpgPort, int gameId,
                            boolean forceRelay) {
    PlayerInfo currentPlayer = playerService.getCurrentPlayer();

    List<String> cmd = buildJvmCommand();
    if (aotCache != null) {
      cmd.add("-XX:AOTCache=" + aotCache.toAbsolutePath());
    }

    List<String> standardIceOptions = List.of("-cp", buildClasspath(iceAdapterJar), ICE_ADAPTER_MAIN_CLASS,
        "--user-id", String.valueOf(currentPlayer.getId()),
        "--game-id", String.valueOf(gameId),
        "--user-name", currentPlayer.getUsername(),
        "--rpc-port", String.valueOf(adapterPort), "--gpgnet-port", String.valueOf(gpgPort), "--access-token",
        tokenRetriever.getRefreshedTokenValue().block(), "--api-root",
        clientProperties.getApi().getBaseUrl() + "/ice");

    cmd.addAll(standardIceOptions);

    if (forceRelay) {
      cmd.add("--force-turn-relay");
      log.debug("Forcing ice adapter relay connection");
    }

    if (forgedAlliancePrefs.isShowIceAdapterDebugWindow()) {
      cmd.add("--debug-window");
      cmd.add("--info-window");
    }

    return cmd;
  }

  /**
   * Builds the command of an AOT training run. The JVM options and classpath match the ones of {@link #buildCommand},
   * as the cache is only usable with a matching classpath. No access token is passed, so the training run does not
   * authenticate against the ICE-Breaker API, and telemetry goes to an address where nothing listens.
   */
  @VisibleForTesting
  List<String> buildTrainingCommand(Path iceAdapterJar, Path aotCacheOutput, int adapterPort, int gpgPort) {
    PlayerInfo currentPlayer = playerService.getCurrentPlayer();

    List<String> cmd = buildJvmCommand();
    cmd.add("-XX:AOTCacheOutput=" + aotCacheOutput.toAbsolutePath());
    cmd.addAll(List.of("-cp", buildClasspath(iceAdapterJar), ICE_ADAPTER_MAIN_CLASS, "--id",
                       String.valueOf(currentPlayer.getId()), "--game-id", String.valueOf(AOT_TRAINING_GAME_ID),
                       "--login", currentPlayer.getUsername(), "--rpc-port", String.valueOf(adapterPort),
                       "--gpgnet-port", String.valueOf(gpgPort), "--icebreaker-base-url",
                       clientProperties.getApi().getBaseUrl() + "/ice", "--telemetry-server",
                       AOT_TRAINING_TELEMETRY_SERVER));
    return cmd;
  }

  private List<String> buildJvmCommand() {
    List<String> cmd = new ArrayList<>();
    cmd.add(operatingSystem.getJavaExecutablePath().toAbsolutePath().toString());

    cmd.addAll(List.of("-XX:+UseZGC", "-Xms128m", "-Xmx512m"));

    if (!forgedAlliancePrefs.isAllowIpv6()) {
      cmd.add("-Dorg.ice4j.ipv6.DISABLED=true");
    }

    return cmd;
  }

  private String buildClasspath(Path iceAdapterJar) {
    return iceAdapterJar.toAbsolutePath() + JavaUtil.CLASSPATH_SEPARATOR + getJavaFXClassPathJars();
  }

  private String getJavaFXClassPathJars() {
    return JavaUtil.CLASS_PATH_LIST.stream()
        .filter(s -> s.contains("javafx-"))
        .collect(Collectors.joining(JavaUtil.CLASSPATH_SEPARATOR));
  }

  @Override
  public void setIceServers(Collection<CoturnServer> coturnServers) {
    iceAdapterProxy.setIceServers(iceServerMapper.map(coturnServers));
  }

  @VisibleForTesting
  void setLobbyInitMode() {
    if (gameType == GameType.MATCHMAKER) {
      iceAdapterProxy.setLobbyInitMode("auto");
    } else {
      iceAdapterProxy.setLobbyInitMode("normal");
    }
  }

  private IceAdapterApi newIceAdapterProxy() {
    return (IceAdapterApi) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{IceAdapterApi.class},
                                                  (Object _, Method method, Object[] args) -> {
          if ("toString".equals(method.getName())) {
            return "ICE adapter proxy";
          }

          List<Object> argList = args == null ? Collections.emptyList() : asList(args);
          JsonRpcPeer currentPeer = peer;
          if (currentPeer == null || !currentPeer.isAlive() && !"quit".equals(method.getName())) {
            log.info("Ignoring call to ICE adapter as we are not connected: {}({})", method.getName(), argList);
            return null;
          }
          log.trace("Calling {}({})", method.getName(), argList);
          CompletableFuture<Object> result = currentPeer.sendRequest(method.getName(), argList, method.getGenericReturnType());
          if (method.getReturnType() == void.class) {
            result.exceptionally(throwable -> {
              log.warn("Call to ICE adapter failed: {}", method.getName(), throwable);
              return null;
            });
            return null;
          }
          return result.join();
        }
    );
  }

  @VisibleForTesting
  void updateGameTypeFromGameInfo(GameLaunchResponse gameLaunchMessage) {
    gameType = gameLaunchMessage.getGameType();
  }

  @Override
  public void destroy() {
    stop();
  }

  @Override
  public void stop() {
    iceAdapterProxy.quit();
    JsonRpcPeer closingPeer = peer;
    peer = null;
    if (closingPeer != null) {
      closingPeer.close();
    }
  }
}
