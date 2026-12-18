package com.faforever.client.fa.relay.ice;

import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.fa.TestExecutables;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.MessageTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.lenient;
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
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;

  @InjectMocks
  private IceAdapterSelector instance;

  @BeforeEach
  public void setUp() {
    lenient().when(adapterProcess.start(anyInt(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(1000));
    lenient().when(builtInNetwork.start(anyInt(), anyBoolean())).thenReturn(CompletableFuture.completedFuture(2000));
    lenient().when(adapterProcess.gameArguments()).thenReturn(List.of());
    lenient().when(builtInNetwork.gameArguments()).thenReturn(List.of("/nativenet"));
  }

  private void gameExe(String builtInNetworkValue) throws Exception {
    Path exe = TestExecutables.write(tempDirectory.resolve("ForgedAlliance.exe"), true, builtInNetworkValue);
    when(forgedAllianceLaunchService.getExecutablePath()).thenReturn(exe);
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
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);
    gameExe("gpgnet");
    instance.start(7, false).get();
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
  public void testBeforeAnyGameTheAdapterProcessAnswers() {
    instance.stop();

    verify(adapterProcess).stop();
  }
}
