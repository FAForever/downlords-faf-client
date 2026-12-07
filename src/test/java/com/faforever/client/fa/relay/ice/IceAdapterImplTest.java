package com.faforever.client.fa.relay.ice;

import com.faforever.client.api.TokenRetriever;
import com.faforever.client.builders.GameLaunchMessageBuilder;
import com.faforever.client.builders.PlayerInfoBuilder;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.GameFullNotifier;
import com.faforever.client.game.GameService;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.mapstruct.MapperSetup;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsPosix;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.ForgedAlliancePrefs;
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

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
  private IceAdapterApi iceAdapterApi;
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;
  @Spy
  private IceServerMapper iceServerMapper = Mappers.getMapper(IceServerMapper.class);

  @BeforeEach
  public void setUp() throws Exception {
    MapperSetup.injectMappers(iceServerMapper);
    ReflectionTestUtils.setField(instance, "iceAdapterProxy", iceAdapterApi, null);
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
  public void testBuildCommandWithAotCache() throws Exception {
    clientProperties.getApi().setBaseUrl("http://faf-api");
    when(operatingSystem.getJavaExecutablePath()).thenReturn(Path.of("some", "path", "java"));
    when(playerService.getCurrentPlayer()).thenReturn(PlayerInfoBuilder.create().defaultValues().get());
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));
    Path aotCache = Path.of("faf-ice-adapter-3.3.14-client-snapshot.aot");

    List<String> command = instance.buildCommand(Path.of("faf-ice-adapter-3.3.14.jar"), aotCache, 0, 0, 4711, false);

    String aotOption = "-XX:AOTCache=" + aotCache.toAbsolutePath();
    assertTrue(command.contains(aotOption));
    assertTrue(command.indexOf(aotOption) < command.indexOf("com.faforever.iceadapter.IceAdapter"));
  }

  @Test
  public void testBuildTrainingCommandMatchesLaunchCommand() throws Exception {
    clientProperties.getApi().setBaseUrl("http://faf-api");
    when(operatingSystem.getJavaExecutablePath()).thenReturn(Path.of("some", "path", "java"));
    PlayerInfo currentPlayer = PlayerInfoBuilder.create().defaultValues().get();
    when(playerService.getCurrentPlayer()).thenReturn(currentPlayer);
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("someToken"));
    Path iceAdapterJar = Path.of("faf-ice-adapter-3.3.14.jar");
    Path aotCache = Path.of("faf-ice-adapter-3.3.14-client-snapshot.aot");
    Path trainingOutput = Path.of("faf-ice-adapter-3.3.14-client-snapshot-training.aot");

    List<String> launchCommand = instance.buildCommand(iceAdapterJar, aotCache, 1, 2, 4711, false);
    List<String> trainingCommand = instance.buildTrainingCommand(iceAdapterJar, trainingOutput, 3, 4);

    assertTrue(trainingCommand.contains("-XX:AOTCacheOutput=" + trainingOutput.toAbsolutePath()));
    assertFalse(trainingCommand.contains("--access-token"));
    assertFalse(trainingCommand.contains("someToken"));
    assertTrue(trainingCommand.contains("--rpc-port"));
    assertEquals("3", trainingCommand.get(trainingCommand.indexOf("--rpc-port") + 1));
    assertEquals("0", trainingCommand.get(trainingCommand.indexOf("--game-id") + 1));
    assertEquals("ws://localhost:1", trainingCommand.get(trainingCommand.indexOf("--telemetry-server") + 1));
    assertFalse(launchCommand.contains("--telemetry-server"));

    // The cache is only usable if JVM options and classpath match the launch command
    int launchClasspathIndex = launchCommand.indexOf("-cp");
    int trainingClasspathIndex = trainingCommand.indexOf("-cp");
    assertEquals(launchCommand.get(launchClasspathIndex + 1), trainingCommand.get(trainingClasspathIndex + 1));
    assertEquals(launchCommand.subList(0, launchClasspathIndex - 1),
                 trainingCommand.subList(0, trainingClasspathIndex - 1));
  }

  @Test
  public void testEnsureAotCacheUsesExistingCache(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = Files.createFile(tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot"));
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);

    assertEquals(aotCache, instance.ensureAotCache(iceAdapterJar, tempDir));
    verifyNoInteractions(playerService);
  }

  @Test
  public void testEnsureAotCacheFallsBackWithoutCacheWhenTrainingFails(@TempDir Path tempDir) throws Exception {
    Path iceAdapterJar = tempDir.resolve("faf-ice-adapter-3.3.14.jar");
    Path aotCache = tempDir.resolve("faf-ice-adapter-3.3.14-client-snapshot.aot");
    when(iceService.getAotCachePath(iceAdapterJar)).thenReturn(aotCache);
    clientProperties.getApi().setBaseUrl("http://faf-api");
    when(operatingSystem.getJavaExecutablePath()).thenReturn(tempDir.resolve("does-not-exist-java"));
    when(playerService.getCurrentPlayer()).thenReturn(PlayerInfoBuilder.create().defaultValues().get());

    assertNull(instance.ensureAotCache(iceAdapterJar, tempDir));
    // A failed training run is not retried within the same session
    assertNull(instance.ensureAotCache(iceAdapterJar, tempDir));

    verify(operatingSystem, times(1)).getJavaExecutablePath();
    verify(iceService, never()).deleteStaleAotCaches(any());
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

}
