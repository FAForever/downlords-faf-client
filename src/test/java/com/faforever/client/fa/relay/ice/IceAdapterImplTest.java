package com.faforever.client.fa.relay.ice;

import com.faforever.client.api.TokenRetriever;
import com.faforever.client.builders.GameLaunchMessageBuilder;
import com.faforever.client.builders.PlayerInfoBuilder;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.GameFullNotifier;
import com.faforever.client.game.GameService;
import com.faforever.client.logging.LoggingService;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.mapstruct.MapperSetup;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsPosix;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.client.preferences.Preferences;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.MessageTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class IceAdapterImplTest extends ServiceTest {

  @InjectMocks
  private IceAdapterImpl instance;
  @Spy
  private OperatingSystem operatingSystem = new OsPosix();
  @Spy
  private ClientProperties clientProperties;
  @Mock
  private PlayerService playerService;
  @Mock
  private FafServerAccessor fafServerAccessor;
  @Mock
  private GameFullNotifier gameFullNotifier;
  @Mock
  private GameService gameService;
  @Mock
  private TokenRetriever tokenRetriever;
  @Mock
  private ObjectFactory<IceAdapterCallbacks> iceAdapterCallbacksFactory;
  @Mock
  private IceService iceService;
  @Mock
  private LoggingService loggingService;
  @Spy
  private Preferences preferences;

  @Mock
  private IceAdapterApi iceAdapterApi;
  @Mock
  private BuiltInNetworkProxy builtInNetwork;
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;
  @Spy
  private IceServerMapper iceServerMapper = Mappers.getMapper(IceServerMapper.class);

  @BeforeEach
  public void setUp() throws Exception {
    MapperSetup.injectMappers(iceServerMapper);
    ReflectionTestUtils.setField(instance, "iceAdapterProxy", iceAdapterApi, null);
  }

  private IceAdapterCallbacks startBuiltIn() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);
    when(iceService.getEffectiveIceAdapterType()).thenReturn(IceAdapterType.BUILT_IN);
    IceAdapterCallbacks callbacks = mock(IceAdapterCallbacks.class);
    when(iceAdapterCallbacksFactory.getObject()).thenReturn(callbacks);
    when(builtInNetwork.start(1, true, callbacks)).thenReturn(CompletableFuture.completedFuture(4000));

    assertEquals(4000, instance.start(1, true).get());
    return callbacks;
  }

  @Test
  public void testBuiltInStartsNoAdapterProcess() throws Exception {
    startBuiltIn();

    verify(iceService, never()).getNewestIceAdapter(anyBoolean());
    verify(builtInNetwork).setLobbyInitMode("normal");
  }

  @Test
  public void testWithBuiltInTheLobbyServersMessagesGoToTheGame() throws Exception {
    startBuiltIn();

    instance.setIceServers(List.of());

    verify(builtInNetwork).setIceServers(List.of());
    verify(iceAdapterApi, never()).setIceServers(any());
  }

  @Test
  public void testBuiltInGivesTheGamesArgumentsUntilStop() throws Exception {
    when(builtInNetwork.gameArguments()).thenReturn(List.of("/nativenet", "/nativenetrelay"));
    startBuiltIn();
    assertEquals(List.of("/nativenet", "/nativenetrelay"), instance.gameArguments());

    instance.stop();

    verify(builtInNetwork).quit();
    assertEquals(List.of(), instance.gameArguments());
  }

  @Test
  public void testAGameCanReturnOnlyWithTheBuiltInNetwork() throws Exception {
    lenient().when(builtInNetwork.canReturn()).thenReturn(true);
    lenient().when(builtInNetwork.returnTimeLeft()).thenReturn(Optional.of(Duration.ofMinutes(2)));
    assertFalse(instance.canReturn());
    lenient().when(builtInNetwork.returnRetryReason()).thenReturn(Optional.of("Nobody answered."));
    assertEquals(Optional.empty(), instance.returnTimeLeft());
    assertEquals(Optional.empty(), instance.returnRetryReason());

    startBuiltIn();
    when(builtInNetwork.returnArguments()).thenReturn(List.of("/nativenet", "/rejoin"));

    assertTrue(instance.canReturn());
    assertEquals(Optional.of(Duration.ofMinutes(2)), instance.returnTimeLeft());
    assertEquals(Optional.of("Nobody answered."), instance.returnRetryReason());
    assertEquals(List.of("/nativenet", "/rejoin"), instance.returnArguments());

    instance.stop();

    assertFalse(instance.canReturn());
  }

  @Test
  public void testAMatchmakerGameKnownBeforeStartGetsAnAutoLobby() throws Exception {
    instance.updateGameTypeFromGameInfo(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());

    startBuiltIn();

    verify(builtInNetwork).setLobbyInitMode("auto");
  }

  @Test
  public void testAMatchmakerGameKnownAfterStartGetsAnAutoLobby() throws Exception {
    startBuiltIn();

    instance.updateGameTypeFromGameInfo(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());

    verify(builtInNetwork).setLobbyInitMode("auto");
  }

  @Test
  public void testTheAdapterProcessGivesTheGameNoArguments() {
    assertEquals(List.of(), instance.gameArguments());
  }

  @Test
  public void onIceAdapterStateChanged() throws Exception {
    instance.onIceAdapterStateChanged("Disconnected");
    instance.onIceAdapterStateChanged("Connected");
    verify(iceAdapterApi, times(1)).quit();
  }

  @Test
  public void onGpgGameMessage() throws Exception {
    instance.onGpgGameMessage(new GpgGameOutboundMessage("GameFull", List.of(), MessageTarget.GAME));
    verify(gameFullNotifier).onGameFull();

    GpgGameOutboundMessage message = new GpgGameOutboundMessage("Test", List.of(), MessageTarget.GAME);
    instance.onGpgGameMessage(message);
    verify(fafServerAccessor).sendGpgMessage(message);
  }

  @Test
  public void testSetMatchmaker() throws Exception {
    instance.updateGameTypeFromGameInfo(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());
    instance.setLobbyInitMode();
    verify(iceAdapterApi).setLobbyInitMode("auto");
  }

  @Test
  public void testSetCustom() throws Exception {
    instance.updateGameTypeFromGameInfo(GameLaunchMessageBuilder.create().defaultValues().get());
    instance.setLobbyInitMode();
    verify(iceAdapterApi).setLobbyInitMode("normal");
  }

  @Test
  public void testBuildCommand() throws Exception {
    Path javaExecutablePath = Path.of("some", "path", "java");

    clientProperties.getApi().setBaseUrl("http://faf-api");

    when(operatingSystem.getJavaExecutablePath()).thenReturn(javaExecutablePath);
    PlayerInfo currentPlayer = PlayerInfoBuilder.create().defaultValues().get();
    when(playerService.getCurrentPlayer()).thenReturn(currentPlayer);
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));
    forgedAlliancePrefs.setShowIceAdapterDebugWindow(true);

    List<String> command = instance.buildCommand(Path.of("faf-ice-adapter-3.3.14.jar"), null, 0, 0, 4711, false);

    assertEquals(javaExecutablePath.toAbsolutePath().toString(), command.getFirst());
    assertEquals("-XX:+UseZGC", command.get(1));
    assertEquals("-Xms128m", command.get(2));
    assertEquals("-Xmx512m", command.get(3));
    assertEquals("-Dorg.ice4j.ipv6.DISABLED=true", command.get(4));
    assertEquals("-cp", command.get(5));
    assertTrue(command.get(6).contains("faf-ice-adapter-3.3.14.jar"));
    assertTrue(command.get(6).contains("javafx-"));
    assertEquals("com.faforever.iceadapter.IceAdapter", command.get(7));
    assertEquals("--user-id", command.get(8));
    assertEquals(String.valueOf(currentPlayer.getId()), command.get(9));
    assertEquals("--game-id", command.get(10));
    assertEquals(String.valueOf(4711), command.get(11));
    assertEquals("--user-name", command.get(12));
    assertEquals(currentPlayer.getUsername(), command.get(13));
    assertEquals("--rpc-port", command.get(14));
    assertEquals(String.valueOf(0), command.get(15));
    assertEquals("--gpgnet-port", command.get(16));
    assertEquals(String.valueOf(0), command.get(17));
    assertEquals("--access-token", command.get(18));
    assertEquals("someToken", command.get(19));
    assertEquals("--api-root", command.get(20));
    assertEquals("http://faf-api/ice", command.get(21));
    assertEquals("--debug-window", command.get(22));
    assertEquals("--info-window", command.get(23));
  }

  @Test
  public void testAllowIpv6() throws Exception {
    Path javaExecutablePath = Path.of("some", "path", "java");

    clientProperties.getApi().setBaseUrl("http://faf-api");

    when(operatingSystem.getJavaExecutablePath()).thenReturn(javaExecutablePath);
    forgedAlliancePrefs.setAllowIpv6(true);
    forgedAlliancePrefs.setShowIceAdapterDebugWindow(true);
    PlayerInfo currentPlayer = PlayerInfoBuilder.create().defaultValues().get();
    when(playerService.getCurrentPlayer()).thenReturn(currentPlayer);
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));

    List<String> command = instance.buildCommand(Path.of("faf-ice-adapter-3.3.14.jar"), null, 0, 0, 4711, false);

    assertFalse(command.contains("-Dorg.ice4j.ipv6.DISABLED=true"));
  }

  @Test
  public void testForceRelay() throws Exception {
    Path javaExecutablePath = Path.of("some", "path", "java");

    clientProperties.getApi().setBaseUrl("http://faf-api");

    when(operatingSystem.getJavaExecutablePath()).thenReturn(javaExecutablePath);
    PlayerInfo currentPlayer = PlayerInfoBuilder.create().defaultValues().get();
    when(playerService.getCurrentPlayer()).thenReturn(currentPlayer);
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));

    List<String> command = instance.buildCommand(Path.of("faf-ice-adapter-3.3.14.jar"), null, 0, 0, 4711, true);

    assertTrue(command.contains("--force-turn-relay"));
  }

  @Test
  public void testBuildCommandWithAotOption() throws Exception {
    clientProperties.getApi().setBaseUrl("http://faf-api");
    when(operatingSystem.getJavaExecutablePath()).thenReturn(Path.of("some", "path", "java"));
    when(playerService.getCurrentPlayer()).thenReturn(PlayerInfoBuilder.create().defaultValues().get());
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));
    String aotOption = "-XX:AOTCache=faf-ice-adapter-3.3.14-client-snapshot.aot";

    List<String> command = instance.buildCommand(Path.of("faf-ice-adapter-3.3.14.jar"), aotOption, 0, 0, 4711, false);

    assertTrue(command.contains(aotOption));
    assertTrue(command.indexOf(aotOption) < command.indexOf("-cp"));
  }

  @Test
  public void testSelectAotModeUsesExistingCache(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = Files.createFile(tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot"));
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);

    IceAdapterImpl.AotMode aotMode = instance.selectAotMode(iceAdapterJar);

    assertEquals("-XX:AOTCache=" + aotCache.toAbsolutePath(), aotMode.jvmOption());
    assertNull(aotMode.trainingOutput());
    verify(iceService, never()).newAotTrainingOutput(any());
  }

  @Test
  public void testSelectAotModeRecordsCacheOnFirstRunOnly(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot");
    Path trainingOutput = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot.1234.training");
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);
    when(iceService.newAotTrainingOutput(aotCache)).thenReturn(trainingOutput);

    IceAdapterImpl.AotMode firstRun = instance.selectAotMode(iceAdapterJar);
    assertEquals("-XX:AOTCacheOutput=" + trainingOutput.toAbsolutePath(), firstRun.jvmOption());
    assertEquals(trainingOutput, firstRun.trainingOutput());

    // While the first run still records, another run neither records nor uses a cache
    IceAdapterImpl.AotMode concurrentRun = instance.selectAotMode(iceAdapterJar);
    assertNull(concurrentRun.jvmOption());
    assertNull(concurrentRun.trainingOutput());
  }

  @Test
  public void testCompleteAotTrainingStoresCacheForLaterRuns(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot");
    Path trainingOutput = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot.1234.training");
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);
    when(iceService.newAotTrainingOutput(aotCache)).thenReturn(trainingOutput);

    instance.selectAotMode(iceAdapterJar);
    Files.writeString(trainingOutput, "cache");
    instance.completeAotTraining(0, trainingOutput, aotCache);

    assertEquals("cache", Files.readString(aotCache));
    assertFalse(Files.exists(trainingOutput));
    verify(iceService).deleteStaleAotCaches(aotCache);
    assertEquals("-XX:AOTCache=" + aotCache.toAbsolutePath(), instance.selectAotMode(iceAdapterJar).jvmOption());
  }

  @Test
  public void testCompleteAotTrainingDiscardsCacheOfFailedRun(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot");
    Path trainingOutput = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot.1234.training");
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);
    when(iceService.newAotTrainingOutput(aotCache)).thenReturn(trainingOutput);

    instance.selectAotMode(iceAdapterJar);
    Files.writeString(trainingOutput, "cache");
    instance.completeAotTraining(1, trainingOutput, aotCache);

    assertFalse(Files.exists(aotCache));
    assertFalse(Files.exists(trainingOutput));
    verify(iceService, never()).deleteStaleAotCaches(any());
    // The next run records again
    assertEquals(trainingOutput, instance.selectAotMode(iceAdapterJar).trainingOutput());
  }

  @Test
  public void testCompleteAotTrainingWithoutWrittenCache(@TempDir Path tempDir) throws Exception {
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot");
    Path trainingOutput = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot.1234.training");

    instance.completeAotTraining(0, trainingOutput, aotCache);

    assertFalse(Files.exists(aotCache));
    verify(iceService, never()).deleteStaleAotCaches(any());
  }

  @Test
  public void testLaunchClearsTrainingWhenBuildingCommandFails(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot-jvm-25.aot");
    Path trainingOutput = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot-jvm-25.aot.1234.training");
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);
    when(iceService.newAotTrainingOutput(aotCache)).thenAnswer(_ -> Files.createFile(trainingOutput));
    when(operatingSystem.getJavaExecutablePath()).thenReturn(tempDir.resolve("java"));
    when(playerService.getCurrentPlayer()).thenReturn(PlayerInfoBuilder.create().defaultValues().get());
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.error(new IllegalStateException("no token")));

    assertThrows(CompletionException.class,
                 () -> instance.launchIceAdapterProcess(iceAdapterJar, tempDir, 0, 0, 4711, false));

    assertFalse(Files.exists(trainingOutput));
    verify(iceService, never()).deleteStaleAotCaches(any());
    // The training is released, so the next launch records again
    Files.deleteIfExists(trainingOutput);
    assertEquals(trainingOutput, instance.selectAotMode(iceAdapterJar).trainingOutput());
  }

  @Test
  public void testLaunchClearsTrainingWhenStartingProcessFails(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot-jvm-25.aot");
    Path trainingOutput = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot-jvm-25.aot.1234.training");
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);
    when(iceService.newAotTrainingOutput(aotCache)).thenAnswer(_ -> Files.createFile(trainingOutput));
    clientProperties.getApi().setBaseUrl("http://faf-api");
    when(operatingSystem.getJavaExecutablePath()).thenReturn(tempDir.resolve("does-not-exist-java"));
    when(playerService.getCurrentPlayer()).thenReturn(PlayerInfoBuilder.create().defaultValues().get());
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));
    preferences.setAdvancedIceLogEnabled(true);

    CompletionException exception = assertThrows(CompletionException.class,
                                                 () -> instance.launchIceAdapterProcess(iceAdapterJar, tempDir, 0, 0,
                                                                                        4711, false));

    assertInstanceOf(IOException.class, exception.getCause());
    assertFalse(Files.exists(trainingOutput));
    verify(iceService, never()).deleteStaleAotCaches(any());
    assertEquals(trainingOutput, instance.selectAotMode(iceAdapterJar).trainingOutput());
  }

  @Test
  public void testStop() throws Exception {
    instance.stop();
    verify(iceAdapterApi).quit();
  }

  @Test
  public void testDestroy() throws Exception {
    instance.destroy();
    verify(iceAdapterApi).quit();
  }

  @Test
  public void testSetIceAdapters() throws Exception {
    CoturnServer coturnServer = new CoturnServer();
    coturnServer.setCredential("test");
    coturnServer.setCredentialType("token");
    coturnServer.setUsername("0:1234");
    coturnServer.setUrls(Set.of(URI.create("turn://test.coturn.com?transport=tcp")));

    instance.setIceServers(List.of(coturnServer));

    ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
    verify(iceAdapterApi).setIceServers(captor.capture());

    List<Map<String, Object>> value = captor.getValue();

    assertEquals(1, value.size());

    Map<String, Object> iceMap = value.getFirst();

    assertEquals(coturnServer.getUsername(), iceMap.get("username"));
    assertEquals(coturnServer.getCredential(), iceMap.get("credential"));
    assertEquals(List.of("turn://test.coturn.com?transport=tcp"), iceMap.get("urls"));
  }

  @Test
  public void testBuildJuiceCommand() throws Exception {
    PlayerInfo player = PlayerInfoBuilder.create().defaultValues().id(42).username("Commander").get();
    when(playerService.getCurrentPlayer()).thenReturn(player);
    Path logFile = Path.of("logs/iceAdapterLogs/juice-ice-adapter-9001.log").toAbsolutePath();
    when(loggingService.getNewJuiceIceAdapterLogFile(9001)).thenReturn(logFile);

    Path binaryPath = Path.of("ice_adapter/juice-ice-adapter-v0.2.0-windows.exe");
    List<String> cmd = instance.buildJuiceCommand(binaryPath, 50001, 50002, 9001, true);

    assertEquals(List.of(
        binaryPath.toAbsolutePath().toString(),
        "--user-id", "42",
        "--game-id", "9001",
        "--user-name", "Commander",
        "--rpc-port", "50001",
        "--gpgnet-port", "50002",
        "--log-file", logFile.toString(),
        "--force-turn-relay"
    ), cmd);
  }

  @Test
  public void testInitializeIceAdapterConnectionFailsFastWhenProcessDies() {
    Process deadProcess = org.mockito.Mockito.mock(Process.class);
    when(deadProcess.isAlive()).thenReturn(false);
    when(deadProcess.exitValue()).thenReturn(1);

    org.junit.jupiter.api.Assertions.assertThrows(
        java.util.concurrent.CompletionException.class,
        () -> instance.initializeIceAdapterConnection(deadProcess, 59999));
  }

}
