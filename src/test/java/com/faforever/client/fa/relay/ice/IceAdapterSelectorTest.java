package com.faforever.client.fa.relay.ice;

import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.fa.TestExecutables;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.lobby.ConnectToPeerGpgCommand;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.IceMsgGpgCommand;
import com.faforever.commons.lobby.MessageTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class IceAdapterSelectorTest extends ServiceTest {

  @TempDir
  public Path tempDirectory;

  @Mock
  private IceAdapterImpl adapterProcess;
  @Mock
  private NativeIceAdapter builtInNetwork;
  @Mock
  private ForgedAllianceLaunchService forgedAllianceLaunchService;
  @Mock
  private FafServerAccessor fafServerAccessor;
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;

  @InjectMocks
  private IceAdapterSelector instance;

  private final Sinks.Many<ConnectToPeerGpgCommand> connectToPeer = Sinks.many().multicast().onBackpressureBuffer();
  private final Sinks.Many<IceMsgGpgCommand> iceMsg = Sinks.many().multicast().onBackpressureBuffer();
  private final Sinks.Many<GameLaunchResponse> launches = Sinks.many().multicast().onBackpressureBuffer();

  @BeforeEach
  public void setUp() {
    lenient().when(fafServerAccessor.getEvents(any())).thenReturn(Flux.never());
    lenient().when(fafServerAccessor.getEvents(ConnectToPeerGpgCommand.class)).thenReturn(connectToPeer.asFlux());
    lenient().when(fafServerAccessor.getEvents(IceMsgGpgCommand.class)).thenReturn(iceMsg.asFlux());
    lenient().when(fafServerAccessor.getEvents(GameLaunchResponse.class)).thenReturn(launches.asFlux());
    lenient().when(adapterProcess.start(anyInt(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(1000));
    lenient().when(builtInNetwork.start(anyInt(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(2000));
    lenient().when(adapterProcess.gameArguments()).thenReturn(List.of());
    lenient().when(builtInNetwork.gameArguments()).thenReturn(List.of("/nativenet"));
    instance.afterPropertiesSet();
  }

  private void gameExe(String builtInNetworkValue) throws Exception {
    Path exe = TestExecutables.write(tempDirectory.resolve("ForgedAlliance.exe"), true, builtInNetworkValue);
    when(forgedAllianceLaunchService.getExecutablePath()).thenReturn(exe);
  }

  private void startBuiltIn() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);
    gameExe("gpgnet");
    instance.start(7, false).get();
  }

  private static ConnectToPeerGpgCommand connectToPeerCommand() {
    ConnectToPeerGpgCommand command = mock(ConnectToPeerGpgCommand.class);
    lenient().when(command.getUsername()).thenReturn("other");
    lenient().when(command.getPeerUid()).thenReturn(9);
    lenient().when(command.isOffer()).thenReturn(true);
    return command;
  }

  @Test
  public void testBuiltInWithAnExeThatTakesIt() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);
    gameExe("gpgnet");

    assertEquals(2000, instance.start(7, false).get());
    assertEquals(List.of("/nativenet"), instance.gameArguments());
    verify(adapterProcess, never()).start(anyInt(), anyBoolean());
  }

  @Test
  public void testBuiltInWithAnExeThatCantFallsBackToTheAdapter() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);
    gameExe(null);

    assertEquals(1000, instance.start(7, false).get());
    assertEquals(List.of(), instance.gameArguments());
    verify(builtInNetwork, never()).start(anyInt(), anyBoolean());
  }

  @Test
  public void testTheAdapterChoiceNeverReadsTheExe() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.JAVA);

    assertEquals(1000, instance.start(7, true).get());
    verify(forgedAllianceLaunchService, never()).getExecutablePath();
  }

  @Test
  public void testCallsGoToTheNetworkChosenForTheGame() throws Exception {
    startBuiltIn();
    GpgGameOutboundMessage message = new GpgGameOutboundMessage("GameState", List.of("Lobby"), MessageTarget.GAME);

    instance.onGpgGameMessage(message);
    instance.setIceServers(List.of());
    instance.stop();

    verify(builtInNetwork).onGpgGameMessage(message);
    verify(builtInNetwork).setIceServers(List.of());
    verify(builtInNetwork).stop();
    verify(adapterProcess, never()).onGpgGameMessage(message);
  }

  @Test
  public void testTheLobbyServersMessagesGoToTheChosenNetwork() throws Exception {
    startBuiltIn();

    connectToPeer.tryEmitNext(connectToPeerCommand());
    IceMsgGpgCommand ice = mock(IceMsgGpgCommand.class);
    when(ice.getSender()).thenReturn(9);
    when(ice.getRecord()).thenReturn("{}");
    iceMsg.tryEmitNext(ice);

    verify(builtInNetwork).connectToPeer("other", 9, true);
    verify(builtInNetwork).iceMsg(9, "{}");
    verify(adapterProcess, never()).connectToPeer(anyString(), anyInt(), anyBoolean());
  }

  @Test
  public void testLobbyMessagesWithNoGameRunningGoNowhere() {
    connectToPeer.tryEmitNext(connectToPeerCommand());

    verify(builtInNetwork, never()).connectToPeer(anyString(), anyInt(), anyBoolean());
    verify(adapterProcess, never()).connectToPeer(anyString(), anyInt(), anyBoolean());
  }

  @Test
  public void testTheGameTypeGoesToTheChosenNetworkBeforeItStarts() throws Exception {
    GameLaunchResponse launch = mock(GameLaunchResponse.class);
    when(launch.getGameType()).thenReturn(GameType.MATCHMAKER);
    launches.tryEmitNext(launch);

    startBuiltIn();

    verify(builtInNetwork).setGameType(GameType.MATCHMAKER);
  }

  @Test
  public void testUsingItBeforeStartFails() {
    assertThrows(IllegalStateException.class, () -> instance.gameArguments());
    assertThrows(IllegalStateException.class, () -> instance.setIceServers(List.of()));
    assertThrows(IllegalStateException.class,
                 () -> instance.onGpgGameMessage(new GpgGameOutboundMessage("GameState", List.of(), MessageTarget.GAME)));
  }

  @Test
  public void testStopEndsTheSelection() throws Exception {
    startBuiltIn();
    instance.stop();

    assertThrows(IllegalStateException.class, () -> instance.gameArguments());
  }

  @Test
  public void testStopWithNoGameStopsNothing() {
    instance.stop();

    verify(adapterProcess, never()).stop();
    verify(builtInNetwork, never()).stop();
  }

  @Test
  public void testANewGameStopsTheNetworkStillSelected() throws Exception {
    startBuiltIn();
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.JAVA);

    instance.start(8, false).get();

    verify(builtInNetwork).stop();
    assertEquals(List.of(), instance.gameArguments());
  }
}
