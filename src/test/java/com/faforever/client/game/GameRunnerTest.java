package com.faforever.client.game;

import com.faforever.client.api.IceSession;
import com.faforever.client.builders.GameInfoBuilder;
import com.faforever.client.builders.GameLaunchMessageBuilder;
import com.faforever.client.builders.NewGameInfoBuilder;
import com.faforever.client.builders.PlayerInfoBuilder;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.discord.DiscordRichPresenceService;
import com.faforever.client.domain.api.LeagueEntry;
import com.faforever.client.domain.api.MapVersion;
import com.faforever.client.domain.server.GameInfo;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.fa.GameParameters;
import com.faforever.client.fa.relay.ice.CoturnService;
import com.faforever.client.fa.relay.ice.IceAdapter;
import com.faforever.client.featuredmod.FeaturedModService;
import com.faforever.client.fx.FxApplicationThreadExecutor;
import com.faforever.client.fx.ObservableConstant;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.game.EnterPasswordController.PasswordEnteredListener;
import com.faforever.client.i18n.I18n;
import com.faforever.client.leaderboard.LeaderboardService;
import com.faforever.client.logging.LoggingService;
import com.faforever.client.map.MapService;
import com.faforever.client.mapstruct.GameMapper;
import com.faforever.client.mapstruct.MapperSetup;
import com.faforever.client.mod.ModService;
import com.faforever.client.net.ConnectionState;
import com.faforever.client.notification.ImmediateNotification;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.notification.ServerNotification;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.LastGamePrefs;
import com.faforever.client.preferences.NotificationPrefs;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.replay.ReplayServer;
import com.faforever.client.task.SimpleTask;
import com.faforever.client.task.TaskService;
import com.faforever.client.test.ServiceTest;
import com.faforever.client.theme.UiService;
import com.faforever.client.ui.StageHolder;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.NoticeInfo;
import javafx.beans.property.SimpleObjectProperty;
import javafx.stage.Stage;
import org.instancio.Instancio;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import reactor.core.publisher.Mono;
import reactor.test.publisher.TestPublisher;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// A hang fails the test with its stack instead of holding the build until the CI limit.
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class GameRunnerTest extends ServiceTest {

  private static final Integer GPG_PORT = 1234;
  private static final int LOCAL_REPLAY_PORT = 15111;

  @InjectMocks
  private GameRunner instance;

  @Mock
  private PreferencesService preferencesService;
  @Mock
  private FafServerAccessor fafServerAccessor;
  @Mock
  private MapService mapService;
  @Mock
  private ForgedAllianceLaunchService forgedAllianceLaunchService;
  @Mock
  private PlayerService playerService;
  @Mock
  private ExecutorService executorService;
  @Mock
  private ReplayServer replayServer;
  @Mock
  private IceAdapter iceAdapter;
  @Mock
  private ModService modService;
  @Mock
  private FeaturedModService featuredModService;
  @Mock
  private LeaderboardService leaderboardService;
  @Mock
  private NotificationService notificationService;
  @Mock
  private GameService gameService;
  @Mock
  private UiService uiService;
  @Mock
  private I18n i18n;
  @Mock
  private PlatformService platformService;
  @Mock
  private DiscordRichPresenceService discordRichPresenceService;
  @Mock
  private LoggingService loggingService;
  @Mock
  private Process process;
  @Mock
  private CoturnService coturnService;
  @Mock
  private FxApplicationThreadExecutor fxApplicationThreadExecutor;
  @Mock
  private TaskService taskService;
  @Mock
  private GamePathHandler gamePathHandler;
  @Spy
  private GameMapper gameMapper = Mappers.getMapper(GameMapper.class);
  @Spy
  private ClientProperties clientProperties;
  @Spy
  private LastGamePrefs lastGamePrefs;
  @Spy
  private NotificationPrefs notificationPrefs;
  @Captor
  private ArgumentCaptor<Supplier<CompletableFuture<Object>>> simpleTaskCaptor;

  @Mock
  private EnterPasswordController enterPasswordController;

  private final TestPublisher<NoticeInfo> testNoticePublisher = TestPublisher.create();

  @BeforeEach
  public void setUp() throws Exception {
    MapperSetup.injectMappers(gameMapper);
    PlayerInfo junitPlayer = PlayerInfoBuilder.create().defaultValues().get();

    lenient().doAnswer(invocation -> {
      Runnable runnable = invocation.getArgument(0);
      runnable.run();
      return null;
    }).when(fxApplicationThreadExecutor).execute(any());
    lenient().when(fafServerAccessor.getEvents(NoticeInfo.class)).thenReturn(testNoticePublisher.flux());
    lenient().when(coturnService.getIceSession(anyInt()))
             .thenReturn(Mono.just(new IceSession("someSessionId", false, List.of())));
    lenient().when(preferencesService.hasValidGamePath()).thenReturn(true);
    lenient().when(fafServerAccessor.connectionStateProperty()).thenReturn(new SimpleObjectProperty<>());
    lenient().when(replayServer.start(anyInt())).thenReturn(completedFuture(LOCAL_REPLAY_PORT));
    lenient().when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(completedFuture(GPG_PORT));
    lenient().when(playerService.getCurrentPlayer()).thenReturn(junitPlayer);
    lenient().when(process.pid()).thenReturn(10L);

    lenient().doAnswer(invocation -> {
      try {
        ((Runnable) invocation.getArgument(0)).run();
      } catch (Exception e) {
        e.printStackTrace();
      }
      return null;
    }).when(executorService).execute(any());

    instance.afterPropertiesSet();

    testNoticePublisher.assertSubscribers(1);
  }

  private void mockStartGameProcess(GameLaunchResponse gameLaunchResponse) throws IOException {
    String mapName = gameLaunchResponse.getMapName();
    if (mapName != null) {
      lenient().when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    }
    lenient().when(forgedAllianceLaunchService.launchOnlineGame(any(), anyInt(), anyInt(), any())).thenReturn(process);
    lenient().when(replayServer.start(anyInt())).thenReturn(completedFuture(LOCAL_REPLAY_PORT));
    lenient().when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(completedFuture(GPG_PORT));
    lenient().when(coturnService.getIceSession(anyInt()))
             .thenReturn(Mono.just(new IceSession("someSessionId", false, List.of())));
    lenient().when(taskService.submitFutureTask(anyString(), simpleTaskCaptor.capture())).thenAnswer(_ -> {
      CompletableFuture<Object> task = simpleTaskCaptor.getValue().get();
      task.join();
      return task;
    });
    lenient().when(process.onExit()).thenReturn(new CompletableFuture<>());
    lenient().when(process.exitValue()).thenReturn(0);
    lenient().when(process.isAlive()).thenReturn(true);
    lenient().when(gameService.observeByUid(anyInt())).thenAnswer(invocation -> ObservableConstant.valueOf(
                 GameInfoBuilder.create().id(invocation.getArgument(0, Integer.class)).get()));
  }

  @Test
  public void testStartOnlineGamePassesTheNetworksArguments() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    when(iceAdapter.gameArguments()).thenReturn(List.of("/nativenet"));
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.startOnlineGame(gameLaunchResponse);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT),
                                                         eq(List.of("/nativenet")));
  }

  @Test
  public void twoRequestsGivenTheSameLaunchResponseStartTheGameOnce() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);

    CompletableFuture<Void> first = instance.startOnlineGame(gameLaunchResponse);
    CompletableFuture<Void> second = instance.startOnlineGame(gameLaunchResponse);

    ExecutionException refused = assertThrows(ExecutionException.class, () -> second.get(5, TimeUnit.SECONDS));
    assertInstanceOf(GameRunner.GameAlreadyStartingException.class, refused.getCause());
    verify(iceAdapter).start(anyInt(), anyBoolean());
    verify(replayServer).start(anyInt());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    assertFalse(first.isDone());

    // Once that game is over, a game can start again.
    exitFuture.complete(process);
    first.get(5, TimeUnit.SECONDS);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    instance.startOnlineGame(gameLaunchResponse);
    verify(iceAdapter, times(2)).start(anyInt(), anyBoolean());
  }

  @Test
  public void anotherGamesLaunchResponseWhileAGameRunsStartsNothing() throws Exception {
    GameLaunchResponse running = GameLaunchMessageBuilder.create().defaultValues().uid(1).get();
    GameLaunchResponse late = GameLaunchMessageBuilder.create().defaultValues().uid(2).get();
    mockStartGameProcess(running);
    instance.startOnlineGame(running);

    CompletableFuture<Void> refused = instance.startOnlineGame(late);

    assertTrue(refused.isCompletedExceptionally());
    verify(iceAdapter).start(eq(1), anyBoolean());
    verify(iceAdapter, never()).start(eq(2), anyBoolean());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    assertTrue(instance.isRunning());
  }

  @Test
  public void aLaunchThatFailsBeforeTheGameStartsLetsTheNextOneStart() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(CompletableFuture.failedFuture(new IOException("no port")))
                                                  .thenReturn(completedFuture(GPG_PORT));

    CompletableFuture<Void> failed = instance.startOnlineGame(gameLaunchResponse);
    assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
    instance.startOnlineGame(gameLaunchResponse);

    verify(iceAdapter, times(2)).start(anyInt(), anyBoolean());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aFailedNetworkStartEndsTheLaunchWithoutWaitingForTheMap() throws Exception {
    GameLaunchResponse slowMap = GameLaunchMessageBuilder.create().defaultValues().mapName("slow_map").get();
    mockStartGameProcess(slowMap);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(CompletableFuture.failedFuture(new IOException("no port")))
                                                  .thenReturn(completedFuture(GPG_PORT));

    CompletableFuture<Void> failed = instance.startOnlineGame(slowMap);

    assertThrows(ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
    verify(iceAdapter).stop();
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().mapName(null).get());
    verify(iceAdapter, times(2)).start(anyInt(), anyBoolean());
  }

  @Test
  public void aNewHostRequestEndsALaunchThatHasntStartedItsGame() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    CompletableFuture<Void> waiting =
        instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).mapName("slow_map").get());

    instance.host(newGameInfo);

    ExecutionException ended = assertThrows(ExecutionException.class, () -> waiting.get(5, TimeUnit.SECONDS));
    assertInstanceOf(CancellationException.class, ended.getCause());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aHostRequestWaitsForTheNetworkStartOfTheLaunchItReplaces() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    CompletableFuture<Integer> networkStarting = new CompletableFuture<>();
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(networkStarting).thenReturn(completedFuture(GPG_PORT));
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).get());

    instance.host(newGameInfo);
    verify(fafServerAccessor, never()).requestHostGame(any());
    networkStarting.complete(GPG_PORT);

    InOrder inOrder = inOrder(iceAdapter, fafServerAccessor);
    inOrder.verify(iceAdapter).stop();
    inOrder.verify(fafServerAccessor).notifyGameEnded();
    inOrder.verify(fafServerAccessor).requestHostGame(newGameInfo);
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(notificationService, never()).addImmediateErrorNotification(any(), anyString());
  }

  @Test
  public void aJoinRequestWaitsForTheNetworkStartOfTheLaunchItReplaces() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();
    mockJoinGame(game);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    CompletableFuture<Integer> networkStarting = new CompletableFuture<>();
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(networkStarting).thenReturn(completedFuture(GPG_PORT));
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).get());

    instance.join(game);
    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());
    networkStarting.complete(GPG_PORT);

    InOrder inOrder = inOrder(iceAdapter, fafServerAccessor);
    inOrder.verify(iceAdapter).stop();
    inOrder.verify(fafServerAccessor).notifyGameEnded();
    inOrder.verify(fafServerAccessor).requestJoinGame(game.getId(), null);
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aGameReplacedJustAfterItStartedIsStoppedWithoutACrashReport() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture).thenReturn(new CompletableFuture<>());
    // The client takes the started game over as running only on the FX thread, which waits here.
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).get());

    instance.host(newGameInfo);
    verify(process).destroy();
    when(process.exitValue()).thenReturn(1);
    exitFuture.complete(process);
    while (!waitingForFx.isEmpty()) {
      waitingForFx.removeFirst().run();
    }

    verify(notificationService, never()).addNotification(any(ImmediateNotification.class));
    verify(fafServerAccessor).requestHostGame(newGameInfo);
  }

  @Test
  public void aKillBeforeTheGameIsKnownAsRunningStopsTheGame() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    // The client takes the started game over as running only on the FX thread, which waits here.
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(gameLaunchResponse);
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());

    testNoticePublisher.next(new NoticeInfo("kill", "test"));

    verify(process).destroy();
  }

  @Test
  public void aKillWhileTheClientTakesTheGameOverStopsItOnceWithoutACrashReport() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(gameLaunchResponse);
    // The FX thread takes the game over as running while the kill is being decided.
    AtomicBoolean takenOver = new AtomicBoolean();
    when(process.isAlive()).thenAnswer(_ -> {
      if (takenOver.compareAndSet(false, true)) {
        while (!waitingForFx.isEmpty()) {
          waitingForFx.removeFirst().run();
        }
      }
      return true;
    });

    testNoticePublisher.next(new NoticeInfo("kill", "test"));
    assertTrue(takenOver.get());
    assertTrue(instance.isRunning());
    // A repeated notice doesn't stop it again.
    testNoticePublisher.next(new NoticeInfo("kill", "test"));
    when(process.exitValue()).thenReturn(1);
    exitFuture.complete(process);
    while (!waitingForFx.isEmpty()) {
      waitingForFx.removeFirst().run();
    }

    verify(process).destroy();
    // Only the server's two notices, no crash report.
    verify(notificationService, times(2)).addNotification(any(ImmediateNotification.class));
    verify(iceAdapter).stop();
  }

  @Test
  public void aKillThatReadsTheTakenOverGameAsNotRunningStillStopsIt() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    when(process.isAlive()).thenReturn(false);
    instance.startOnlineGame(gameLaunchResponse);
    // The client took the game over, but a kill handled off the FX thread can still read it as not running.
    assertFalse(instance.isRunning());
    when(process.isAlive()).thenReturn(true);

    testNoticePublisher.next(new NoticeInfo("kill", "test"));

    verify(process).destroy();
  }

  @Test
  public void aKillWhileAnEndedGameIsCleanedUpStopsNothingAndKeepsItsCrashReport() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(gameLaunchResponse);
    waitingForFx.removeFirst().run();
    when(process.exitValue()).thenReturn(1);
    when(process.isAlive()).thenReturn(false);
    // The game exits; the launch's last step waits for the FX thread.
    exitFuture.complete(process);

    testNoticePublisher.next(new NoticeInfo("kill", "test"));
    while (!waitingForFx.isEmpty()) {
      waitingForFx.removeFirst().run();
    }

    verify(process, never()).destroy();
    // The server's notice and the crash report.
    verify(notificationService, times(2)).addNotification(any(ImmediateNotification.class));
  }

  @Test
  public void cancellingTheMatchmakerBeforeTheGameIsKnownAsRunningStopsItAndTellsThePlayer() throws Exception {
    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());
    // The client takes the started game over as running only on the FX thread, which waits here.
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startSearchMatchmaker();
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());

    instance.stopSearchMatchmaker();

    verify(process).destroy();
    verify(notificationService).addNotification(any(ServerNotification.class));
  }

  @Test
  public void aHostRequestAfterAGameEndedWaitsForThatGamesCleanup() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture).thenReturn(new CompletableFuture<>());
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).get());
    waitingForFx.removeFirst().run();
    when(process.exitValue()).thenReturn(0);
    when(process.isAlive()).thenReturn(false);
    // The game exits; the launch's last step waits for the FX thread.
    exitFuture.complete(process);

    instance.host(newGameInfo);
    verify(fafServerAccessor, never()).requestHostGame(any());
    while (!waitingForFx.isEmpty()) {
      waitingForFx.removeFirst().run();
    }

    verify(fafServerAccessor).requestHostGame(newGameInfo);
    verify(forgedAllianceLaunchService, times(2)).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(process, never()).destroy();
  }

  @Test
  public void aHostRequestReplacedWhileAnEndedGameIsCleanedUpIsNeverSent() throws Exception {
    NewGameInfo first = NewGameInfoBuilder.create().defaultValues().title("first").get();
    NewGameInfo second = NewGameInfoBuilder.create().defaultValues().title("second").get();
    mockHostGame(second);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture).thenReturn(new CompletableFuture<>());
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).get());
    waitingForFx.removeFirst().run();
    when(process.exitValue()).thenReturn(0);
    when(process.isAlive()).thenReturn(false);
    exitFuture.complete(process);

    instance.host(first);
    instance.host(second);
    while (!waitingForFx.isEmpty()) {
      waitingForFx.removeFirst().run();
    }

    verify(fafServerAccessor, never()).requestHostGame(first);
    verify(fafServerAccessor).requestHostGame(second);
  }

  @Test
  public void aHostRequestReplacedWhileItsGameIsPreparedIsNeverSent() throws Exception {
    NewGameInfo first = NewGameInfoBuilder.create().defaultValues().title("first").get();
    NewGameInfo second = NewGameInfoBuilder.create().defaultValues().title("second").get();
    mockHostGame(second);
    CompletableFuture<Void> modUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(modUpdate);

    instance.host(first);
    instance.host(second);
    modUpdate.complete(null);

    verify(fafServerAccessor, never()).requestHostGame(first);
    verify(fafServerAccessor).requestHostGame(second);
  }

  @Test
  public void aJoinRequestReplacedByAHostRequestWhileItsGameIsPreparedIsNeverSent() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    CompletableFuture<Void> modUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(modUpdate);

    instance.join(game);
    instance.host(newGameInfo);
    modUpdate.complete(null);

    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());
    verify(fafServerAccessor).requestHostGame(newGameInfo);
  }

  @Test
  public void aJoinRequestAfterAGameEndedWaitsForThatGamesCleanup() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();
    mockJoinGame(game);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture).thenReturn(new CompletableFuture<>());
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().uid(7).get());
    waitingForFx.removeFirst().run();
    when(process.exitValue()).thenReturn(0);
    when(process.isAlive()).thenReturn(false);
    // The game exits; the launch's last step waits for the FX thread.
    exitFuture.complete(process);

    instance.join(game);
    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());
    while (!waitingForFx.isEmpty()) {
      waitingForFx.removeFirst().run();
    }

    verify(fafServerAccessor).requestJoinGame(game.getId(), null);
    verify(process, never()).destroy();
  }

  @Test
  public void cancellingTheMatchmakerEndsAMatchedLaunchThatHasntStartedItsGame() throws Exception {
    GameLaunchResponse slowMap = GameLaunchMessageBuilder.create()
                                                         .defaultValues()
                                                         .gameType(GameType.MATCHMAKER)
                                                         .mapName("slow_map")
                                                         .get();
    mockMatchmakerGame(slowMap);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    instance.startSearchMatchmaker();

    instance.stopSearchMatchmaker();

    verify(iceAdapter).stop();
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void theServerEndingALaunchThatHasntStartedItsGameEndsIt() throws Exception {
    GameLaunchResponse slowMap = GameLaunchMessageBuilder.create().defaultValues().mapName("slow_map").get();
    mockStartGameProcess(slowMap);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    CompletableFuture<Void> waiting = instance.startOnlineGame(slowMap);

    testNoticePublisher.next(new NoticeInfo("kill", "test"));

    ExecutionException ended = assertThrows(ExecutionException.class, () -> waiting.get(5, TimeUnit.SECONDS));
    assertInstanceOf(CancellationException.class, ended.getCause());
    verify(iceAdapter).stop();
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aMatchmakerSearchStartedWhileAGameIsStartingListensAtOnceAndLeavesItsFiles() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockMatchmakerGame(gameLaunchResponse);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    // The network doesn't finish starting, so the game is still being started.
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    CompletableFuture<Integer> networkStarting = new CompletableFuture<>();
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(networkStarting);
    instance.startOnlineGame(gameLaunchResponse);

    instance.startSearchMatchmaker();
    networkStarting.completeExceptionally(new IOException("no port"));

    verify(fafServerAccessor).startSearchMatchmaker();
    verify(featuredModService, never()).updateFeaturedModToLatest(any(), anyBoolean());
    verify(notificationService, never()).addImmediateWarnNotification("game.gameRunning");
  }

  @Test
  public void aMatchThatArrivesWhileAnotherGameIsStartingIsRefused() throws Exception {
    GameLaunchResponse starting = GameLaunchMessageBuilder.create().defaultValues().uid(7).get();
    mockMatchmakerGame(starting);
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    CompletableFuture<Integer> networkStarting = new CompletableFuture<>();
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(networkStarting);
    instance.startOnlineGame(starting);
    instance.startSearchMatchmaker();

    matchFound.complete(GameLaunchMessageBuilder.create().defaultValues().uid(8).gameType(GameType.MATCHMAKER).get());
    networkStarting.completeExceptionally(new IOException("no port"));

    verify(iceAdapter).start(anyInt(), anyBoolean());
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(featuredModService, never()).updateFeaturedModToLatest(any(), anyBoolean());
  }

  @Test
  public void aMatchmakerSearchWhileAHostRequestWaitsForTheServerLeavesTheFiles() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    when(fafServerAccessor.requestHostGame(any())).thenReturn(new CompletableFuture<>());
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    instance.host(newGameInfo);

    instance.startSearchMatchmaker();

    // Only the host request's own preparation.
    verify(featuredModService).updateFeaturedModToLatest(any(), anyBoolean());
  }

  @Test
  public void aMatchedLaunchUpdatesTheFilesOnceItHoldsTheSlotAndCancellingDuringThatEndsIt() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get();
    mockMatchmakerGame(matched);
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    CompletableFuture<Void> matchedUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenReturn(matchedUpdate);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    instance.startSearchMatchmaker();
    matchFound.complete(matched);
    verify(featuredModService, times(2)).updateFeaturedModToLatest(KnownFeaturedMod.FAF.getTechnicalName(), false);
    assertTrue(instance.isLaunching());

    instance.stopSearchMatchmaker();
    // The ended launch keeps the slot until its file update is over.
    assertTrue(instance.isLaunching());
    matchedUpdate.complete(null);

    assertFalse(instance.isLaunching());
    verify(iceAdapter).stop();
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aMatchThatArrivesDuringTheEarlyFileUpdateStartsOnceTheUpdateIsDone() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get();
    mockMatchmakerGame(matched);
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    CompletableFuture<Void> earlyUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(earlyUpdate)
                                                                          .thenReturn(completedFuture(null));
    instance.startSearchMatchmaker();

    matchFound.complete(matched);
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
    earlyUpdate.complete(null);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aMatchThatArrivesWhileAHostRequestPreparesItsFilesIsRefused() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    CompletableFuture<Void> hostUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(hostUpdate);
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    instance.host(newGameInfo);
    instance.startSearchMatchmaker();

    matchFound.complete(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());

    // Only the host request's own preparation, and no matched launch.
    verify(featuredModService).updateFeaturedModToLatest(any(), anyBoolean());
    verify(iceAdapter, never()).start(anyInt(), anyBoolean());
  }

  @Test
  public void aHostRequestAfterAStoppedSearchWaitsForItsEarlyFileUpdate() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().featuredModName("fafdevelop").get();
    mockHostGame(newGameInfo);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    CompletableFuture<Void> earlyUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(earlyUpdate)
                                                                          .thenReturn(completedFuture(null));
    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();

    instance.host(newGameInfo);
    verify(featuredModService, never()).updateFeaturedModToLatest("fafdevelop", false);
    earlyUpdate.complete(null);

    InOrder inOrder = inOrder(featuredModService);
    inOrder.verify(featuredModService).updateFeaturedModToLatest(KnownFeaturedMod.FAF.getTechnicalName(), false);
    inOrder.verify(featuredModService).updateFeaturedModToLatest("fafdevelop", false);
    verify(fafServerAccessor).requestHostGame(newGameInfo);
  }

  @Test
  public void aJoinRequestAfterAStoppedSearchWaitsForItsEarlyFileUpdate() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();
    mockJoinGame(game);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    CompletableFuture<Void> earlyUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(earlyUpdate)
                                                                          .thenReturn(completedFuture(null));
    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();

    instance.join(game);
    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());
    earlyUpdate.complete(null);

    verify(fafServerAccessor).requestJoinGame(game.getId(), null);
  }

  @Test
  public void aSecondStoppedSearchStillLetsAHostRequestWaitForTheFirstSearchsUpdate() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().featuredModName("fafdevelop").get();
    mockHostGame(newGameInfo);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    CompletableFuture<Void> firstUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(firstUpdate)
                                                                          .thenReturn(completedFuture(null));
    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();
    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();

    instance.host(newGameInfo);
    // The second search's update waits for the first one too.
    verify(featuredModService).updateFeaturedModToLatest(any(), anyBoolean());
    firstUpdate.complete(null);

    InOrder inOrder = inOrder(featuredModService);
    inOrder.verify(featuredModService, times(2)).updateFeaturedModToLatest(KnownFeaturedMod.FAF.getTechnicalName(),
                                                                           false);
    inOrder.verify(featuredModService).updateFeaturedModToLatest("fafdevelop", false);
  }

  @Test
  public void aMatchThatArrivesAfterTheSearchStoppedStartsNothing() throws Exception {
    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    instance.startSearchMatchmaker();

    instance.stopSearchMatchmaker();
    matchFound.complete(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());

    verify(iceAdapter, never()).start(anyInt(), anyBoolean());
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aMatchmakerSearchStoppedWhileWaitingForAStartingGamePreparesNothing() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockMatchmakerGame(gameLaunchResponse);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    CompletableFuture<Integer> networkStarting = new CompletableFuture<>();
    when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(networkStarting);
    instance.startOnlineGame(gameLaunchResponse);
    instance.startSearchMatchmaker();

    instance.stopSearchMatchmaker();
    networkStarting.completeExceptionally(new IOException("no port"));

    verify(featuredModService, never()).updateFeaturedModToLatest(any(), anyBoolean());
  }

  @Test
  public void cancellingTheMatchmakerLeavesACustomGameThatIsStarting() throws Exception {
    GameLaunchResponse custom = GameLaunchMessageBuilder.create().defaultValues().mapName("slow_map").get();
    mockMatchmakerGame(custom);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    instance.startSearchMatchmaker();
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    // An earlier host request's game starts while the search waits.
    CompletableFuture<Void> starting = instance.startOnlineGame(custom);

    instance.stopSearchMatchmaker();

    assertFalse(starting.isDone());
    verify(iceAdapter, never()).stop();
  }

  @Test
  public void aKillWhileTheLaunchLooksUpItsMapEndsIt() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().mapName("map").get();
    mockStartGameProcess(gameLaunchResponse);
    when(mapService.downloadIfNecessary("map")).thenAnswer(_ -> {
      testNoticePublisher.next(new NoticeInfo("kill", "test"));
      return Mono.empty();
    });

    CompletableFuture<Void> launch = instance.startOnlineGame(gameLaunchResponse);

    ExecutionException ended = assertThrows(ExecutionException.class, () -> launch.get(5, TimeUnit.SECONDS));
    assertInstanceOf(CancellationException.class, ended.getCause());
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aHostRequestWhoseGameAnotherRequestStartedShowsNoError() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    // Both requests wait for the server, which answers once: both get that answer.
    CompletableFuture<GameLaunchResponse> launchResponse = new CompletableFuture<>();
    when(fafServerAccessor.requestHostGame(any())).thenReturn(launchResponse);

    instance.host(newGameInfo);
    instance.host(newGameInfo);
    launchResponse.complete(GameLaunchMessageBuilder.create()
                                                   .defaultValues()
                                                   .featuredMod(newGameInfo.featuredModName())
                                                   .mapName(newGameInfo.map())
                                                   .gameType(GameType.CUSTOM)
                                                   .get());

    verify(fafServerAccessor, times(2)).requestHostGame(newGameInfo);
    verify(iceAdapter).start(anyInt(), anyBoolean());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(notificationService, never()).addImmediateErrorNotification(any(), anyString());
  }

  @Test
  public void testStartOnlineGlobalGame() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);

    CompletableFuture<Process> exitFuture = new CompletableFuture<>();

    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);

    ArgumentCaptor<GameParameters> captor = ArgumentCaptor.forClass(GameParameters.class);
    verify(forgedAllianceLaunchService).launchOnlineGame(captor.capture(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), any());
    GameParameters gameParameters = captor.getValue();
    Integer uid = gameParameters.uid();

    verify(fafServerAccessor).setPingIntervalSeconds(5);
    verify(fafServerAccessor).setTimeoutLoginReconnectSeconds(5);
    verify(leaderboardService, never()).getActiveLeagueEntryForPlayer(any(), any());
    verify(mapService, never()).downloadIfNecessary(any());
    verify(replayServer).start(uid);
    verify(iceAdapter).start(uid, false);
    verify(coturnService).getIceSession(uid);
    verify(iceAdapter).setIceServers(anyCollection());
    assertTrue(instance.isRunning());
    assertEquals(uid, instance.getRunningGame().getId());
    assertEquals(10L, instance.getRunningProcessId());
    assertNotNull(instance.getRunningGame());

    assertNull(gameParameters.league());

    exitFuture.complete(process);

    verify(iceAdapter).stop();
    verify(replayServer).stop();
    verify(fafServerAccessor).notifyGameEnded();
    verify(fafServerAccessor).setPingIntervalSeconds(25);
    verify(fafServerAccessor).setTimeoutLoginReconnectSeconds(30);
    verify(notificationService).addNotification(any(PersistentNotification.class));
    assertFalse(instance.isRunning());
    assertNull(instance.getRunningProcessId());
    assertNull(instance.getRunningGame());
  }

  @Test
  public void testStartOnlineMatchmakerGameNoLeaderboardEntry() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create()
                                                                    .defaultValues()
                                                                    .mapName("test")
                                                                    .ratingType("ladder_1v1")
                                                                    .get();
    mockStartGameProcess(gameLaunchResponse);
    when(leaderboardService.getActiveLeagueEntryForPlayer(any(), any())).thenReturn(Mono.empty());

    instance.startOnlineGame(gameLaunchResponse);

    ArgumentCaptor<GameParameters> captor = ArgumentCaptor.forClass(GameParameters.class);
    verify(forgedAllianceLaunchService).launchOnlineGame(captor.capture(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), any());
    GameParameters gameParameters = captor.getValue();

    verify(leaderboardService).getActiveLeagueEntryForPlayer(any(), eq(gameParameters.leaderboard()));
    verify(mapService).downloadIfNecessary(gameParameters.mapName());

    assertNotNull(gameParameters.league());
    assertEquals("unlisted", gameParameters.league().division());
    assertNull(gameParameters.league().subDivision());
  }

  @Test
  public void testStartOnlineMatchmakerGameWithLeaderboardEntry() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create()
                                                                    .defaultValues()
                                                                    .mapName("test")
                                                                    .ratingType("ladder_1v1")
                                                                    .get();
    mockStartGameProcess(gameLaunchResponse);
    LeagueEntry leagueEntry = Instancio.create(LeagueEntry.class);
    when(leaderboardService.getActiveLeagueEntryForPlayer(any(), any())).thenReturn(Mono.just(leagueEntry));

    instance.startOnlineGame(gameLaunchResponse);

    ArgumentCaptor<GameParameters> captor = ArgumentCaptor.forClass(GameParameters.class);
    verify(forgedAllianceLaunchService).launchOnlineGame(captor.capture(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), any());
    GameParameters gameParameters = captor.getValue();

    verify(leaderboardService).getActiveLeagueEntryForPlayer(any(), eq(gameParameters.leaderboard()));
    verify(mapService).downloadIfNecessary(gameParameters.mapName());

    assertNotNull(gameParameters.league());
    assertEquals(leagueEntry.subdivision().division().nameKey(), gameParameters.league().division());
    assertEquals(leagueEntry.subdivision().nameKey(), gameParameters.league().subDivision());
  }

  @Test
  public void testRestoreGameSessionListener() throws Exception {
    GameLaunchResponse gameLaunchMessage = GameLaunchMessageBuilder.create().defaultValues().get();

    mockStartGameProcess(gameLaunchMessage);

    SimpleObjectProperty<ConnectionState> connectionState = new SimpleObjectProperty<>();
    when(fafServerAccessor.connectionStateProperty()).thenReturn(connectionState);

    instance.afterPropertiesSet();
    instance.startOnlineGame(gameLaunchMessage);

    connectionState.set(ConnectionState.DISCONNECTED);
    connectionState.set(ConnectionState.CONNECTED);

    verify(fafServerAccessor).restoreGameSession(anyInt());
  }

  @Test
  public void testStartOnlineGameBadKnownExit() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);

    CompletableFuture<Process> exitFuture = new CompletableFuture<>();

    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);

    when(process.exitValue()).thenReturn(-1073741515);
    exitFuture.complete(process);

    verify(notificationService).addImmediateWarnNotification(anyString());
  }

  @Test
  public void testStartOnlineGameBadUnknownExit() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);

    CompletableFuture<Process> exitFuture = new CompletableFuture<>();

    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);

    when(process.exitValue()).thenReturn(-1);
    exitFuture.complete(process);

    verify(notificationService).addNotification(any(ImmediateNotification.class));
  }

  @Test
  public void testStartOnlineGameThenKill() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);

    CompletableFuture<Process> exitFuture = new CompletableFuture<>();

    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);

    when(process.exitValue()).thenReturn(-1);
    doAnswer(invocation -> {
      exitFuture.complete(process);
      return null;
    }).when(process).destroy();

    testNoticePublisher.next(new NoticeInfo("kill", "test"));

    verify(iceAdapter).stop();
    verify(process).destroy();
    verify(notificationService).addNotification(any(ImmediateNotification.class));
  }

  @Test
  public void testPrepareGameWithoutMapOrMods() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));

    instance.prepareAndLaunchGameWhenReady("faf", Set.of(), null, () -> completedFuture(gameLaunchResponse));

    verify(featuredModService).updateFeaturedModToLatest("faf", false);
    verify(modService, never()).downloadAndEnableMods(any());
    verify(mapService, never()).downloadIfNecessary(any());
  }

  @Test
  public void testPrepareGameWitMap() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());

    instance.prepareAndLaunchGameWhenReady("faf", Set.of(), "testMap", () -> completedFuture(gameLaunchResponse));

    verify(featuredModService).updateFeaturedModToLatest("faf", false);
    verify(mapService).downloadIfNecessary(any());
    verify(modService, never()).downloadAndEnableMods(any());
  }

  @Test
  public void testPrepareGameWitMods() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    when(modService.downloadAndEnableMods(any())).thenReturn(Mono.empty());

    instance.prepareAndLaunchGameWhenReady("faf", Set.of("uid"), null, () -> completedFuture(gameLaunchResponse));

    verify(featuredModService).updateFeaturedModToLatest("faf", false);
    verify(modService).downloadAndEnableMods(any());
    verify(mapService, never()).downloadIfNecessary(any());
  }

  private void mockJoinGame(GameInfo game) throws IOException {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create()
                                                                    .defaultValues()
                                                                    .gameType(game.getGameType())
                                                                    .mapName(game.getMapFolderName())
                                                                    .featuredMod(game.getFeaturedMod())
                                                                    .get();

    lenient().when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    lenient().when(fafServerAccessor.requestJoinGame(anyInt(), any())).thenReturn(completedFuture(gameLaunchResponse));
    lenient().when(modService.downloadAndEnableMods(anySet())).thenReturn(Mono.empty());
    lenient().when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    mockStartGameProcess(gameLaunchResponse);
  }

  @Test
  public void testJoinGame() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();

    mockJoinGame(game);

    instance.join(game);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).requestJoinGame(anyInt(), any());
  }

  @Test
  public void testJoinGameWhileRunning() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();

    mockJoinGame(game);
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.join(game);
    instance.join(game);

    verify(notificationService).addImmediateWarnNotification(anyString());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).requestJoinGame(eq(game.getId()), any());
  }

  @Test
  public void testJoinGameNoValidPath() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues().get();

    mockJoinGame(game);
    when(preferencesService.hasValidGamePath()).thenReturn(false);

    CompletableFuture<Void> pathChosenFuture = new CompletableFuture<>();
    when(gamePathHandler.chooseAndValidateGameDirectory()).thenReturn(pathChosenFuture);

    instance.join(game);

    verify(gamePathHandler).chooseAndValidateGameDirectory();

    when(preferencesService.hasValidGamePath()).thenReturn(true);
    pathChosenFuture.complete(null);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).requestJoinGame(anyInt(), any());
  }

  @Test
  public void testJoinGameWaitingForMatchmaker() throws Exception {
    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    instance.startSearchMatchmaker();

    instance.join(GameInfoBuilder.create().defaultValues().get());

    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());
  }

  @Test
  public void testJoinGameRatingTooLow() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues()
                                   .ratingMax(-100)
                                   .get();

    mockJoinGame(game);

    instance.join(game);

    ArgumentCaptor<ImmediateNotification> captor = ArgumentCaptor.forClass(ImmediateNotification.class);

    verify(notificationService).addNotification(captor.capture());

    ImmediateNotification value = captor.getValue();

    value.actions().getFirst().run();

    verify(fafServerAccessor).requestJoinGame(anyInt(), any());
  }

  @Test
  public void testJoinGameRatingTooHigh() throws Exception {
    GameInfo game = GameInfoBuilder.create().defaultValues()
                                   .ratingMin(5000)
                                   .get();

    mockJoinGame(game);

    instance.join(game);

    ArgumentCaptor<ImmediateNotification> captor = ArgumentCaptor.forClass(ImmediateNotification.class);

    verify(notificationService).addNotification(captor.capture());

    ImmediateNotification value = captor.getValue();

    value.actions().getFirst().run();

    verify(fafServerAccessor).requestJoinGame(anyInt(), any());
  }

  @Test
  public void testJoinGameWithPassword() throws Exception {
    StageHolder.setStage(mock(Stage.class));
    when(uiService.loadFxml("theme/enter_password.fxml")).thenReturn(enterPasswordController);

    GameInfo game = GameInfoBuilder.create().defaultValues().passwordProtected(true).get();

    mockJoinGame(game);
    instance.join(game);

    verify(enterPasswordController).showPasswordDialog(any());
    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());

    ArgumentCaptor<PasswordEnteredListener> captor = ArgumentCaptor.forClass(PasswordEnteredListener.class);
    verify(enterPasswordController).setPasswordEnteredListener(captor.capture());

    PasswordEnteredListener listener = captor.getValue();
    listener.onPasswordEntered(game, "test", false);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).requestJoinGame(game.getId(), "test");
  }

  private void mockHostGame(NewGameInfo newGameInfo) throws IOException {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create()
                                                                    .defaultValues()
                                                                    .featuredMod(newGameInfo.featuredModName())
                                                                    .mapName(newGameInfo.map())
                                                                    .gameType(GameType.CUSTOM)
                                                                    .get();

    lenient().when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    lenient().when(fafServerAccessor.requestHostGame(any())).thenReturn(completedFuture(gameLaunchResponse));
    lenient().when(modService.downloadAndEnableMods(anySet())).thenReturn(Mono.empty());
    lenient().when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    lenient().when(gameService.observeByUid(anyInt()))
             .thenReturn(ObservableConstant.valueOf(GameInfoBuilder.create().defaultValues().get()));
    mockStartGameProcess(gameLaunchResponse);
  }

  @Test
  public void testHostGame() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);

    instance.host(newGameInfo);

    verify(fafServerAccessor).requestHostGame(newGameInfo);
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), any());
  }

  @Test
  public void testHostGameWhileRunning() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.host(newGameInfo);
    instance.host(newGameInfo);

    verify(notificationService).addImmediateWarnNotification(anyString());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).requestHostGame(newGameInfo);
  }

  @Test
  public void testHostGameNoValidPath() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    when(preferencesService.hasValidGamePath()).thenReturn(false);

    CompletableFuture<Void> pathChosenFuture = new CompletableFuture<>();
    when(gamePathHandler.chooseAndValidateGameDirectory()).thenReturn(pathChosenFuture);

    instance.host(newGameInfo);

    verify(gamePathHandler).chooseAndValidateGameDirectory();

    when(preferencesService.hasValidGamePath()).thenReturn(true);
    pathChosenFuture.complete(null);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).requestHostGame(newGameInfo);
  }

  @Test
  public void testHostGameWaitingForMatchmaker() throws Exception {
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    instance.startSearchMatchmaker();

    instance.host(NewGameInfoBuilder.create().defaultValues().get());

    verify(fafServerAccessor, never()).requestHostGame(any());
  }

  private void mockMatchmakerGame(GameLaunchResponse gameLaunchResponse) throws IOException {
    lenient().when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    lenient().when(fafServerAccessor.startSearchMatchmaker()).thenReturn(completedFuture(gameLaunchResponse));
    lenient().when(modService.downloadAndEnableMods(anySet())).thenReturn(Mono.empty());
    mockStartGameProcess(gameLaunchResponse);
  }

  @Test
  public void testStartSearch() throws Exception {
    mockMatchmakerGame(new GameLaunchMessageBuilder().defaultValues().get());

    instance.startSearchMatchmaker();

    verify(fafServerAccessor).startSearchMatchmaker();
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void testStartSearchWhileRunning() throws Exception {
    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.startSearchMatchmaker();
    instance.startSearchMatchmaker();

    verify(notificationService).addImmediateWarnNotification(anyString());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).startSearchMatchmaker();
  }

  @Test
  public void testStartSearchNoValidPath() throws Exception {
    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());
    when(preferencesService.hasValidGamePath()).thenReturn(false);

    CompletableFuture<Void> pathChosenFuture = new CompletableFuture<>();
    when(gamePathHandler.chooseAndValidateGameDirectory()).thenReturn(pathChosenFuture);

    instance.startSearchMatchmaker();

    verify(gamePathHandler).chooseAndValidateGameDirectory();

    when(preferencesService.hasValidGamePath()).thenReturn(true);
    pathChosenFuture.complete(null);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
    verify(fafServerAccessor).startSearchMatchmaker();
  }

  @Test
  public void testStartSearchWaitingForMatchmaker() throws Exception {
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());

    instance.startSearchMatchmaker();
    instance.startSearchMatchmaker();

    verify(fafServerAccessor).startSearchMatchmaker();
  }

  @Test
  public void testStartStopStartSearchWaitingForMatchmaker() throws Exception {
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();
    instance.startSearchMatchmaker();

    verify(fafServerAccessor, times(2)).startSearchMatchmaker();
  }

  @Test
  public void testStopSearchForMatchmakerWhileRunning() throws Exception {
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());

    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());

    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();

    verify(fafServerAccessor).startSearchMatchmaker();
    verify(process).destroy();
  }

  @Test
  public void testLaunchTutorial() {
    when(preferencesService.hasValidGamePath()).thenReturn(true);
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    when(process.isAlive()).thenReturn(true);

    MapVersion mapVersion = Instancio.create(MapVersion.class);
    instance.launchTutorial(mapVersion, "tut");

    verify(mapService).downloadIfNecessary(mapVersion.folderName());
    verify(featuredModService).updateFeaturedModToLatest(KnownFeaturedMod.TUTORIALS.getTechnicalName(), false);
    verify(forgedAllianceLaunchService).launchOfflineGame("tut");
    assertEquals(10L, instance.getRunningProcessId());
  }

  @Test
  public void aTutorialDoesntStartWhileAnOnlineLaunchHoldsTheGameSlot() throws Exception {
    GameLaunchResponse slowMap = GameLaunchMessageBuilder.create().defaultValues().mapName("slow_map").get();
    mockStartGameProcess(slowMap);
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    instance.startOnlineGame(slowMap);

    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    verify(notificationService).addImmediateWarnNotification("game.gameRunning");
    verify(featuredModService, never()).updateFeaturedModToLatest(any(), anyBoolean());
    verify(forgedAllianceLaunchService, never()).launchOfflineGame(any());
  }

  @Test
  public void aMatchThatArrivesWhileATutorialStartsIsRefused() throws Exception {
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(new CompletableFuture<>());
    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    CompletableFuture<Void> matched = instance.startOnlineGame(
        GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get());

    ExecutionException refused = assertThrows(ExecutionException.class, () -> matched.get(5, TimeUnit.SECONDS));
    assertInstanceOf(GameRunner.GameAlreadyStartingException.class, refused.getCause());
    verify(iceAdapter, never()).start(anyInt(), anyBoolean());
  }

  @Test
  public void aKillStopsARunningTutorialAndFreesTheGameSlotWhenItExits() throws Exception {
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);
    when(process.isAlive()).thenReturn(true);
    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");
    assertTrue(instance.isLaunching());

    testNoticePublisher.next(new NoticeInfo("kill", "test"));
    verify(process).destroy();
    when(process.exitValue()).thenReturn(1);
    exitFuture.complete(process);

    assertFalse(instance.isLaunching());
  }

  @Test
  public void aKillNoticeLeavesATutorialThatIsStillPreparing() throws Exception {
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    CompletableFuture<Void> tutorialUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(tutorialUpdate);
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    testNoticePublisher.next(new NoticeInfo("kill", "test"));
    tutorialUpdate.complete(null);

    verify(forgedAllianceLaunchService).launchOfflineGame("tut");
  }

  @Test
  public void aTutorialWhoseUpdateFailsFreesTheSlotWithoutWaitingForItsMap() throws Exception {
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.never());
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(
        CompletableFuture.failedFuture(new IOException("update failed")));

    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    assertFalse(instance.isLaunching());
    verify(forgedAllianceLaunchService, never()).launchOfflineGame(any());
  }

  @Test
  public void aHostRequestReplacesATutorialWhoseMapIsStillDownloading() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.never()).thenReturn(Mono.empty());
    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    instance.host(newGameInfo);

    verify(fafServerAccessor).requestHostGame(newGameInfo);
    verify(forgedAllianceLaunchService, never()).launchOfflineGame(any());
  }

  @Test
  public void aMapThatArrivesAfterTheTutorialWasReplacedDoesntStartIt() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    CompletableFuture<Void> tutorialMap = new CompletableFuture<>();
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.fromFuture(tutorialMap)).thenReturn(Mono.empty());
    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");
    instance.host(newGameInfo);

    tutorialMap.complete(null);

    verify(forgedAllianceLaunchService, never()).launchOfflineGame(any());
  }

  @Test
  public void aKillStopsATutorialWhoseGameStartedBeforeTheClientKnowsItAsRunning() throws Exception {
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.isAlive()).thenReturn(true);
    // The client takes the started game over as running only on the FX thread, which waits here.
    List<Runnable> waitingForFx = new ArrayList<>();
    doAnswer(invocation -> waitingForFx.add(invocation.getArgument(0))).when(fxApplicationThreadExecutor).execute(any());
    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");
    verify(forgedAllianceLaunchService).launchOfflineGame("tut");

    testNoticePublisher.next(new NoticeInfo("kill", "test"));

    verify(process).destroy();
  }

  @Test
  public void aTutorialAfterAHostRequestCancelledByAPasswordJoinWaitsForTheHostsUpdate() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().featuredModName("fafdevelop").get();
    mockHostGame(newGameInfo);
    CompletableFuture<Void> hostUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(hostUpdate)
                                                                          .thenReturn(completedFuture(null));
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    StageHolder.setStage(mock(Stage.class));
    when(uiService.loadFxml("theme/enter_password.fxml")).thenReturn(enterPasswordController);
    instance.host(newGameInfo);
    // The join stops at the password dialog, having cancelled the host request; the host's update goes on.
    instance.join(GameInfoBuilder.create().defaultValues().passwordProtected(true).get());

    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");
    verify(featuredModService, never()).updateFeaturedModToLatest(KnownFeaturedMod.TUTORIALS.getTechnicalName(), false);
    hostUpdate.complete(null);

    verify(featuredModService).updateFeaturedModToLatest(KnownFeaturedMod.TUTORIALS.getTechnicalName(), false);
    verify(fafServerAccessor, never()).requestHostGame(any());
  }

  @Test
  public void aMatchedLaunchThatFailsToStartKeepsTheSlotUntilItsUpdateSettles() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create()
                                                         .defaultValues()
                                                         .gameType(GameType.MATCHMAKER)
                                                         .mapName("bad_map")
                                                         .get();
    mockMatchmakerGame(matched);
    when(mapService.downloadIfNecessary("bad_map")).thenThrow(new IllegalStateException("bad vault url"));
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    CompletableFuture<Void> matchedUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenReturn(matchedUpdate);
    instance.startSearchMatchmaker();

    matchFound.complete(matched);
    assertTrue(instance.isLaunching());
    matchedUpdate.complete(null);

    assertFalse(instance.isLaunching());
  }

  @Test
  public void aMatchedLaunchThatFailsToStartFreesTheSlotWhenItsUpdateFails() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create()
                                                         .defaultValues()
                                                         .gameType(GameType.MATCHMAKER)
                                                         .mapName("bad_map")
                                                         .get();
    mockMatchmakerGame(matched);
    when(mapService.downloadIfNecessary("bad_map")).thenThrow(new IllegalStateException("bad vault url"));
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    CompletableFuture<Void> matchedUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenReturn(matchedUpdate);
    instance.startSearchMatchmaker();
    matchFound.complete(matched);

    matchedUpdate.completeExceptionally(new IOException("update failed"));

    assertFalse(instance.isLaunching());
  }

  @Test
  public void gameFileUpdatesRunOneAfterAnother() {
    CompletableFuture<Void> first = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(first)
                                                                          .thenReturn(completedFuture(null));

    instance.updateGameFiles("faf");
    CompletableFuture<Void> second = instance.updateGameFiles("fafdevelop");
    verify(featuredModService, never()).updateFeaturedModToLatest("fafdevelop", false);
    first.completeExceptionally(new IOException("update failed"));

    verify(featuredModService).updateFeaturedModToLatest("fafdevelop", false);
    assertTrue(second.isDone());
  }

  @Test
  public void anOfflineGameAfterAHostRequestCancelledByAPasswordJoinWaitsForTheHostsUpdate() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().featuredModName("fafdevelop").get();
    mockHostGame(newGameInfo);
    CompletableFuture<Void> hostUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(hostUpdate);
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    StageHolder.setStage(mock(Stage.class));
    when(uiService.loadFxml("theme/enter_password.fxml")).thenReturn(enterPasswordController);
    instance.host(newGameInfo);
    // The join stops at the password dialog, having cancelled the host request; the host's update goes on.
    instance.join(GameInfoBuilder.create().defaultValues().passwordProtected(true).get());

    instance.startOffline();
    verify(forgedAllianceLaunchService, after(500).never()).launchOfflineGame(any());
    hostUpdate.complete(null);

    verify(forgedAllianceLaunchService, timeout(5000)).launchOfflineGame(null);
    verify(fafServerAccessor, never()).requestHostGame(any());
  }

  @Test
  public void anOfflineGameStartsOnceAnUpdateItWaitedForFails() throws Exception {
    CompletableFuture<Void> update = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(update);
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    instance.updateGameFiles("faf");

    instance.startOffline();
    update.completeExceptionally(new IOException("update failed"));

    verify(forgedAllianceLaunchService, timeout(5000)).launchOfflineGame(null);
    verify(notificationService, never()).addImmediateErrorNotification(any(), eq("tutorial.launchFailed"));
  }

  @Test
  public void aHostRequestWhileAnOfflineGameWaitsForAnUpdateReplacesIt() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    CompletableFuture<Void> update = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(update)
                                                                          .thenReturn(completedFuture(null));
    instance.updateGameFiles("faf");
    instance.startOffline();

    instance.host(newGameInfo);
    verify(fafServerAccessor, never()).requestHostGame(any());
    update.complete(null);

    verify(fafServerAccessor, timeout(5000)).requestHostGame(newGameInfo);
    verify(forgedAllianceLaunchService, timeout(5000)).launchOnlineGame(any(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT),
                                                                         any());
    verify(forgedAllianceLaunchService, never()).launchOfflineGame(any());
  }

  @Test
  public void anOfflineGameStartsWithNoUpdateRunningAndASecondStartIsRefused() throws Exception {
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.startOffline();
    instance.startOffline();

    verify(forgedAllianceLaunchService, timeout(5000)).launchOfflineGame(null);
    verify(forgedAllianceLaunchService, after(500).times(1)).launchOfflineGame(any());
    verify(notificationService).addImmediateWarnNotification("game.gameRunning");
  }

  @Test
  public void aTutorialWaitsForAStoppedSearchsEarlyUpdateBeforeItsOwn() throws Exception {
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(new CompletableFuture<>());
    CompletableFuture<Void> earlyUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(earlyUpdate)
                                                                          .thenReturn(completedFuture(null));
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    instance.startSearchMatchmaker();
    instance.stopSearchMatchmaker();

    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");
    verify(featuredModService, never()).updateFeaturedModToLatest(KnownFeaturedMod.TUTORIALS.getTechnicalName(), false);
    earlyUpdate.complete(null);

    verify(featuredModService).updateFeaturedModToLatest(KnownFeaturedMod.TUTORIALS.getTechnicalName(), false);
    verify(forgedAllianceLaunchService).launchOfflineGame("tut");
  }

  @Test
  public void aTutorialDoesntStartWhileAHostRequestPreparesItsFiles() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(new CompletableFuture<>());
    instance.host(newGameInfo);

    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    verify(notificationService).addImmediateWarnNotification("game.gameRunning");
    verify(featuredModService).updateFeaturedModToLatest(any(), anyBoolean());
  }

  @Test
  public void aMatchedLaunchWhoseFileUpdateFailsEndsWithoutWaitingForTheMap() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create()
                                                         .defaultValues()
                                                         .gameType(GameType.MATCHMAKER)
                                                         .mapName("slow_map")
                                                         .get();
    mockMatchmakerGame(matched);
    when(mapService.downloadIfNecessary("slow_map")).thenReturn(Mono.never());
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(completedFuture(matched));
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenReturn(CompletableFuture.failedFuture(
                                                                              new IOException("update failed")));
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());

    instance.startSearchMatchmaker();

    assertFalse(instance.isLaunching());
    verify(iceAdapter, never()).start(anyInt(), anyBoolean());
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void aMatchedLaunchEndedDuringItsFileUpdateDoesntStartItsNetwork() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get();
    mockMatchmakerGame(matched);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(completedFuture(matched));
    CompletableFuture<Void> matchedUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenReturn(matchedUpdate);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());
    instance.startSearchMatchmaker();

    instance.stopSearchMatchmaker();
    matchedUpdate.complete(null);

    verify(iceAdapter, never()).start(anyInt(), anyBoolean());
    assertFalse(instance.isLaunching());
  }

  @Test
  public void aSearchStoppedOnceItsMatchedLaunchHoldsTheSlotEndsThatLaunch() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get();
    mockMatchmakerGame(matched);
    CompletableFuture<GameLaunchResponse> matchFound = new CompletableFuture<>();
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(matchFound);
    // The stop lands while the matched launch, already holding the slot, starts its file update.
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenAnswer(_ -> {
                                                                            instance.stopSearchMatchmaker();
                                                                            return completedFuture(null);
                                                                          });
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());

    instance.startSearchMatchmaker();

    matchFound.complete(matched);

    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), any());
    assertFalse(instance.isLaunching());
  }

  @Test
  public void aMatchedLaunchStartsItsNetworkOnlyAfterItsFileUpdate() throws Exception {
    GameLaunchResponse matched = GameLaunchMessageBuilder.create().defaultValues().gameType(GameType.MATCHMAKER).get();
    mockMatchmakerGame(matched);
    when(fafServerAccessor.startSearchMatchmaker()).thenReturn(completedFuture(matched));
    CompletableFuture<Void> matchedUpdate = new CompletableFuture<>();
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null))
                                                                          .thenReturn(matchedUpdate);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<?>>>getArgument(1).get()).when(taskService)
                                                                                     .submitFutureTask(anyString(), any());

    instance.startSearchMatchmaker();
    verify(iceAdapter, never()).start(anyInt(), anyBoolean());
    matchedUpdate.complete(null);

    verify(iceAdapter).start(anyInt(), anyBoolean());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void testLaunchTutorialGameRunning() {
    when(preferencesService.hasValidGamePath()).thenReturn(true);
    when(mapService.downloadIfNecessary(any())).thenReturn(Mono.empty());
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(featuredModService.updateFeaturedModToLatest(any(), anyBoolean())).thenReturn(completedFuture(null));
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    when(process.isAlive()).thenReturn(true);

    MapVersion mapVersion = Instancio.create(MapVersion.class);
    instance.launchTutorial(mapVersion, "tut");
    instance.launchTutorial(mapVersion, "tut");

    verify(forgedAllianceLaunchService).launchOfflineGame("tut");
  }

  @Test
  public void testLaunchTutorialIfNoGameSet() {
    when(preferencesService.hasValidGamePath()).thenReturn(false);
    when(gamePathHandler.chooseAndValidateGameDirectory()).thenReturn(new CompletableFuture<>());

    instance.launchTutorial(Instancio.create(MapVersion.class), "tut");

    verify(gamePathHandler).chooseAndValidateGameDirectory();
  }

  @Test
  @Disabled("Flaky Test")
  public void testOfflineGame() throws IOException {
    when(preferencesService.hasValidGamePath()).thenReturn(true);
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);

    instance.startOffline();

    verify(forgedAllianceLaunchService).launchOfflineGame(null);
  }

  @Test
  @Disabled("Race condition")
  public void testOfflineGameRunning() throws IOException {
    when(preferencesService.hasValidGamePath()).thenReturn(true);
    when(forgedAllianceLaunchService.launchOfflineGame(any())).thenReturn(process);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    when(process.isAlive()).thenReturn(true);

    instance.startOffline();
    instance.startOffline();

    verify(forgedAllianceLaunchService).launchOfflineGame(null);
  }

  @Test
  public void testOfflineGameInvalidPath() {
    when(preferencesService.hasValidGamePath()).thenReturn(false);
    when(gamePathHandler.chooseAndValidateGameDirectory()).thenReturn(new CompletableFuture<>());

    instance.startOffline();

    verify(gamePathHandler).chooseAndValidateGameDirectory();
  }
}
