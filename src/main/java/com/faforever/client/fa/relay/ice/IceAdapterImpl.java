package com.faforever.client.fa.relay.ice;

import com.faforever.client.api.TokenRetriever;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.GameFullNotifier;
import com.faforever.client.logging.LoggingService;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsUtils;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static java.util.Arrays.asList;

@Component
@Lazy
@Slf4j
@RequiredArgsConstructor
public class IceAdapterImpl implements IceAdapter, InitializingBean, DisposableBean {

  private static final int CONNECTION_ATTEMPTS = 50;
  private static final int CONNECTION_ATTEMPT_DELAY_MILLIS = 250;
  private static final int RECENT_GAME_TYPES = 8;
  private static final String ICE_ADAPTER_MAIN_CLASS = "com.faforever.iceadapter.IceAdapter";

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
  private final LoggingService loggingService;
  private final BuiltInNetworkProxy builtInNetwork;

  private final IceAdapterApi adapterProcessProxy = newIceAdapterProxy();
  // What the lobby server's messages go to: the adapter process, or the built-in network while the game runs its own.
  private volatile IceAdapterApi iceAdapterProxy = adapterProcessProxy;
  private volatile int startedGameId;
  // The game type of the last few launch responses by game id: a game's lobby gets its own response's mode, also when
  // a response for another game, which GameRunner refuses while this one starts, came after it.
  private final Map<Integer, GameType> recentGameTypes = Collections.synchronizedMap(new LinkedHashMap<>() {
    @Override
    protected boolean removeEldestEntry(Map.Entry<Integer, GameType> eldest) {
      return size() > RECENT_GAME_TYPES;
    }
  });
  /** AOT caches currently being recorded by a running ICE adapter, so only one run records each cache. */
  private final Set<Path> aotCachesInTraining = ConcurrentHashMap.newKeySet();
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
    // Only the adapter process reports this; a late report from an earlier one doesn't stop the built-in network.
    if ("Disconnected".equals(newState) && iceAdapterProxy != builtInNetwork) {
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
    IceAdapterType requestedType = forgedAlliancePrefs.getIceAdapterType();
    IceAdapterType effectiveType = iceService.getEffectiveIceAdapterType();
    if (requestedType == IceAdapterType.JUICE && effectiveType != IceAdapterType.JUICE) {
      log.warn("Juice ICE adapter is not supported on this OS, falling back to Java ICE adapter");
    }
    if (requestedType == IceAdapterType.BUILT_IN && effectiveType != IceAdapterType.BUILT_IN) {
      log.warn("The game can't run its own network, falling back to Java ICE adapter");
    }

    startedGameId = gameId;
    if (effectiveType == IceAdapterType.BUILT_IN) {
      iceAdapterProxy = builtInNetwork;
      CompletableFuture<Integer> gpgPort = builtInNetwork.start(gameId, forceRelay, iceAdapterCallbacksFactory.getObject());
      setLobbyInitMode();
      return gpgPort;
    }
    iceAdapterProxy = adapterProcessProxy;

    return iceService.getNewestIceAdapter(forgedAlliancePrefs.isUseIceAdapterPreRelease())
                     .toFuture()
                     .thenApplyAsync(artifactPath -> {
                       Path workDirectory = Path.of(System.getProperty("nativeDir", "lib")).toAbsolutePath();

                       int adapterPort;
                       int gpgPort;
                       try (
                           ServerSocket adapterTestSocket = new ServerSocket(0);
                           ServerSocket gpgTestSocket = new ServerSocket(0)
                       ) {
                         adapterPort = adapterTestSocket.getLocalPort();
                         gpgPort = gpgTestSocket.getLocalPort();
                       } catch (IOException exception) {
                         throw new CompletionException("Unable to find open port for ICE and GPG", exception);
                       }

                       Process process = launchIceAdapterProcess(effectiveType, artifactPath, workDirectory,
                                                                 adapterPort, gpgPort, gameId, forceRelay);

                       initializeIceAdapterConnection(process, adapterPort);

                       return gpgPort;
                     });
  }

  @VisibleForTesting
  void launchIceAdapterProcess(Path iceAdapterJar, Path workDirectory, int adapterPort, int gpgPort, int gameId,
                               boolean forceRelay) {
    launchIceAdapterProcess(IceAdapterType.JAVA, iceAdapterJar, workDirectory, adapterPort, gpgPort, gameId, forceRelay);
  }

  /**
   * Builds the command and starts the ICE adapter process. For {@link IceAdapterType#JAVA}, if this launch records the
   * AOT cache but the process cannot be started, the recording is abandoned so that a later launch records it again.
   * Once the process has started, its exit completes the recording instead.
   */
  @VisibleForTesting
  Process launchIceAdapterProcess(IceAdapterType type, Path artifactPath, Path workDirectory, int adapterPort,
                                  int gpgPort, int gameId, boolean forceRelay) {
    if (type == IceAdapterType.JUICE) {
      Process process;
      try {
        List<String> cmd = buildJuiceCommand(artifactPath, adapterPort, gpgPort, gameId, forceRelay);
        process = createIceAdapterProcessBuilder(workDirectory, cmd).start();
      } catch (IOException | RuntimeException e) {
        throw e instanceof CompletionException completionException ? completionException : new CompletionException(e);
      }
      handleIceAdapterProcess(process);
      return process;
    }

    AotMode aotMode = selectAotMode(artifactPath);
    Process process;
    try {
      List<String> cmd = buildCommand(artifactPath, aotMode.jvmOption(), adapterPort, gpgPort, gameId, forceRelay);
      process = createIceAdapterProcessBuilder(workDirectory, cmd).start();
    } catch (IOException | RuntimeException e) {
      abandonAotTraining(aotMode);
      throw e instanceof CompletionException completionException ? completionException : new CompletionException(e);
    }

    if (aotMode.trainingOutput() != null) {
      process.onExit()
             .thenAccept(
                 finished -> completeAotTraining(finished.exitValue(), aotMode.trainingOutput(), aotMode.aotCache()));
    }
    handleIceAdapterProcess(process);
    return process;
  }

  /** Releases the recording of a launch that never started, deleting anything already written for it. */
  private void abandonAotTraining(AotMode aotMode) {
    if (aotMode.trainingOutput() == null) {
      return;
    }

    aotCachesInTraining.remove(aotMode.aotCache());
    try {
      Files.deleteIfExists(aotMode.trainingOutput());
    } catch (IOException e) {
      log.warn("Could not delete recorded ICE adapter AOT cache `{}`", aotMode.trainingOutput(), e);
    }
  }

  /**
   * How a launch of the ICE adapter uses the AOT cache: it either uses an existing cache, records a new one, or (if
   * another running adapter is already recording it) does neither.
   *
   * @param jvmOption the JVM option to pass, {@code null} for none
   * @param trainingOutput the file the JVM records the cache to, {@code null} if this launch does not record
   */
  @VisibleForTesting
  record AotMode(String jvmOption, Path aotCache, Path trainingOutput) {}

  /**
   * Uses the AOT cache of the given ICE adapter jar if it exists. Otherwise this launch becomes the training run: the
   * JVM records the cache while the adapter runs as usual and writes it on exit, so the game start is not delayed.
   */
  @VisibleForTesting
  AotMode selectAotMode(Path iceAdapterJar) {
    Path aotCache = iceService.getAotCachePath(iceAdapterJar);
    if (Files.isRegularFile(aotCache)) {
      return new AotMode("-XX:AOTCache=" + aotCache.toAbsolutePath(), aotCache, null);
    }

    if (!aotCachesInTraining.add(aotCache)) {
      log.info("ICE adapter AOT cache `{}` is already being recorded, launching without it", aotCache);
      return new AotMode(null, aotCache, null);
    }

    try {
      Path trainingOutput = iceService.newAotTrainingOutput(aotCache);
      log.info("Recording ICE adapter AOT cache `{}` during this run", aotCache);
      return new AotMode("-XX:AOTCacheOutput=" + trainingOutput.toAbsolutePath(), aotCache, trainingOutput);
    } catch (IOException e) {
      aotCachesInTraining.remove(aotCache);
      log.warn("Could not prepare recording of ICE adapter AOT cache `{}`, launching without it", aotCache, e);
      return new AotMode(null, aotCache, null);
    }
  }

  /**
   * Moves the cache recorded by a training run into place once the adapter has exited. The JVM writes the cache to a
   * temporary file so a partially written cache is never used.
   */
  @VisibleForTesting
  void completeAotTraining(int exitCode, Path trainingOutput, Path aotCache) {
    try {
      if (exitCode != 0) {
        log.warn("ICE adapter exited with code {}, discarding recorded AOT cache", exitCode);
      } else if (!Files.isRegularFile(trainingOutput) || Files.size(trainingOutput) == 0) {
        log.warn("ICE adapter did not write an AOT cache to `{}`", trainingOutput);
      } else {
        Files.move(trainingOutput, aotCache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        log.info("Created ICE adapter AOT cache `{}`", aotCache);
        iceService.deleteStaleAotCaches(aotCache);
      }
    } catch (IOException e) {
      log.warn("Could not store ICE adapter AOT cache `{}`", aotCache, e);
    } finally {
      aotCachesInTraining.remove(aotCache);
      try {
        Files.deleteIfExists(trainingOutput);
      } catch (IOException e) {
        log.warn("Could not delete recorded ICE adapter AOT cache `{}`", trainingOutput, e);
      }
    }
  }

  private ProcessBuilder createIceAdapterProcessBuilder(Path workDirectory, List<String> cmd) {
    ProcessBuilder processBuilder = new ProcessBuilder();
    processBuilder.directory(workDirectory.toFile());
    processBuilder.command(cmd);
    processBuilder.environment()
        .put("LOG_DIR", operatingSystem.getLoggingDirectory().resolve("iceAdapterLogs").toAbsolutePath().toString());

    log.info("Starting ICE adapter with command: {}", cmd);
    if (preferences.isAdvancedIceLogEnabled()) {
      advancedLogger.info("\n\n");
    }
    return processBuilder;
  }

  private void handleIceAdapterProcess(Process process) {
    boolean advancedIceLogEnabled = preferences.isAdvancedIceLogEnabled();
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
    initializeIceAdapterConnection(null, adapterPort);
  }

  @VisibleForTesting
  void initializeIceAdapterConnection(Process process, int adapterPort) {
    for (int attempt = 0; attempt < CONNECTION_ATTEMPTS; attempt++) {
      if (process != null && !process.isAlive()) {
        throw new CompletionException(new IllegalStateException(
            "ICE adapter process terminated prematurely with exit code " + process.exitValue()));
      }

      try {
        peer = JsonRpcPeer.connect("127.0.0.1", adapterPort, iceAdapterCallbacksFactory.getObject());

        setLobbyInitMode();
        return;
      } catch (IOException e) {
        log.warn("Could not connect to ICE adapter (attempt {}/{})", attempt + 1, CONNECTION_ATTEMPTS);
      }

      // Wait as the socket fails too fast on unix/linux not giving the adapter enough time to start
      try {
        Thread.sleep(CONNECTION_ATTEMPT_DELAY_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new CompletionException("Interrupted while waiting for ICE adapter", e);
      }
    }

    throw new CompletionException(new IllegalStateException(
        "Could not connect to ICE adapter on port " + adapterPort + " after " + CONNECTION_ATTEMPTS + " attempts"));
  }

  @VisibleForTesting
  List<String> buildJuiceCommand(Path binaryPath, int adapterPort, int gpgPort, int gameId, boolean forceRelay)
      throws IOException {
    PlayerInfo currentPlayer = playerService.getCurrentPlayer();
    Path logFile = loggingService.getNewJuiceIceAdapterLogFile(gameId);

    List<String> cmd = new ArrayList<>();
    cmd.add(binaryPath.toAbsolutePath().toString());
    addCommonIceArguments(cmd, currentPlayer, adapterPort, gpgPort, gameId);
    cmd.addAll(List.of("--log-file", logFile.toAbsolutePath().toString()));
    addForceRelayArgument(cmd, IceAdapterType.JUICE, forceRelay);

    return cmd;
  }

  @VisibleForTesting
  List<String> buildCommand(Path iceAdapterJar, String aotOption, int adapterPort, int gpgPort, int gameId,
                            boolean forceRelay) {
    PlayerInfo currentPlayer = playerService.getCurrentPlayer();

    String classpath = iceAdapterJar.toAbsolutePath() + JavaUtil.CLASSPATH_SEPARATOR + getJavaFXClassPathJars();

    List<String> cmd = new ArrayList<>();
    cmd.add(operatingSystem.getJavaExecutablePath().toAbsolutePath().toString());

    cmd.addAll(List.of("-XX:+UseZGC", "-Xms128m", "-Xmx512m"));

    if (!forgedAlliancePrefs.isAllowIpv6()) {
      cmd.add("-Dorg.ice4j.ipv6.DISABLED=true");
    }

    if (aotOption != null) {
      cmd.add(aotOption);
    }

    cmd.addAll(List.of("-cp", classpath, ICE_ADAPTER_MAIN_CLASS));
    addCommonIceArguments(cmd, currentPlayer, adapterPort, gpgPort, gameId);
    cmd.addAll(List.of(
        "--access-token", tokenRetriever.getRefreshedTokenValue().block(),
        "--api-root", clientProperties.getApi().getBaseUrl() + "/ice"
    ));

    addForceRelayArgument(cmd, IceAdapterType.JAVA, forceRelay);

    if (forgedAlliancePrefs.isShowIceAdapterDebugWindow()) {
      cmd.add("--debug-window");
      cmd.add("--info-window");
    }

    return cmd;
  }

  private void addCommonIceArguments(List<String> cmd, PlayerInfo currentPlayer, int adapterPort, int gpgPort,
                                     int gameId) {
    cmd.addAll(List.of(
        "--user-id", String.valueOf(currentPlayer.getId()),
        "--game-id", String.valueOf(gameId),
        "--user-name", currentPlayer.getUsername(),
        "--rpc-port", String.valueOf(adapterPort),
        "--gpgnet-port", String.valueOf(gpgPort)
    ));
  }

  private void addForceRelayArgument(List<String> cmd, IceAdapterType type, boolean forceRelay) {
    if (forceRelay) {
      cmd.add("--force-turn-relay");
      log.debug("Forcing {} ICE adapter relay connection", type);
    }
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
    if (recentGameTypes.getOrDefault(startedGameId, gameType) == GameType.MATCHMAKER) {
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
    recentGameTypes.put(gameLaunchMessage.getUid(), gameLaunchMessage.getGameType());
    // The built-in network started without waiting for a connection, possibly before this arrived; the game asks for
    // its lobby only later. A response for another game, which GameRunner refuses while this one starts, changes nothing.
    if (iceAdapterProxy == builtInNetwork && gameLaunchMessage.getUid() == startedGameId) {
      setLobbyInitMode();
    }
  }

  @Override
  public void destroy() {
    stop();
  }

  @Override
  public List<String> gameArguments() {
    return iceAdapterProxy == builtInNetwork ? builtInNetwork.gameArguments() : List.of();
  }

  @Override
  public void stop() {
    IceAdapterApi stopping = iceAdapterProxy;
    iceAdapterProxy = adapterProcessProxy;
    stopping.quit();
    JsonRpcPeer closingPeer = peer;
    peer = null;
    if (closingPeer != null) {
      closingPeer.close();
    }
  }
}
