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
import com.faforever.client.util.TimeService;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameStatus;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.NoticeInfo;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.stage.Stage;
import org.instancio.Instancio;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import reactor.core.publisher.Mono;
import reactor.test.publisher.TestPublisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
  @Mock
  private DesyncReportService desyncReportService;
  @Mock
  private TimeService timeService;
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

  @TempDir
  private Path logDirectory;

  private final TestPublisher<NoticeInfo> testNoticePublisher = TestPublisher.create();
  private final ReadOnlyObjectWrapper<PlayerInfo> currentPlayer = new ReadOnlyObjectWrapper<>();

  @BeforeEach
  public void setUp() throws Exception {
    MapperSetup.injectMappers(gameMapper);
    PlayerInfo junitPlayer = PlayerInfoBuilder.create().defaultValues().get();
    currentPlayer.set(junitPlayer);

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
    lenient().when(playerService.currentPlayerProperty()).thenReturn(currentPlayer.getReadOnlyProperty());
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
    lenient().when(forgedAllianceLaunchService.launchOnlineGame(any(), anyInt(), anyInt(), anyList())).thenReturn(process);
    lenient().when(replayServer.start(anyInt())).thenReturn(completedFuture(LOCAL_REPLAY_PORT));
    lenient().when(iceAdapter.start(anyInt(), anyBoolean())).thenReturn(completedFuture(GPG_PORT));
    lenient().when(coturnService.getIceSession(anyInt()))
             .thenReturn(Mono.just(new IceSession("someSessionId", false, List.of())));
    lenient().when(taskService.submitFutureTask(anyString(), simpleTaskCaptor.capture())).thenAnswer(_ -> {
      CompletableFuture<Object> task = simpleTaskCaptor.getValue().get();
      task.get(15, TimeUnit.SECONDS);
      return task;
    });
    lenient().when(process.onExit()).thenReturn(new CompletableFuture<>());
    lenient().when(process.exitValue()).thenReturn(0);
    lenient().when(process.isAlive()).thenReturn(true);
    lenient().when(gameService.observeByUid(anyInt())).thenAnswer(invocation -> ObservableConstant.valueOf(
                 GameInfoBuilder.create().id(invocation.getArgument(0, Integer.class)).get()));
  }

  @Test
  public void testIceServersThatCantBeSetStartNoGameAndStopTheNetwork() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    doAnswer(invocation -> invocation.<Supplier<CompletableFuture<Object>>>getArgument(1).get()).when(taskService)
                                                                                         .submitFutureTask(anyString(), any());
    doThrow(new IllegalArgumentException("Unable to write the ICE server list")).when(iceAdapter)
                                                                                 .setIceServers(anyCollection());

    CompletableFuture<Void> launch = instance.startOnlineGame(gameLaunchResponse);

    Throwable cause = assertThrows(ExecutionException.class, () -> launch.get(10, TimeUnit.SECONDS)).getCause();
    while (cause instanceof CompletionException && cause.getCause() != null) {
      cause = cause.getCause();
    }
    assertInstanceOf(IllegalArgumentException.class, cause);
    verify(forgedAllianceLaunchService, never()).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
    verify(iceAdapter).stop();
  }

  @Test
  public void testStartOnlineGamePassesTheNetworksGameArguments() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    when(process.onExit()).thenReturn(new CompletableFuture<>());
    when(iceAdapter.gameArguments()).thenReturn(List.of("/nativenet"));

    instance.startOnlineGame(gameLaunchResponse);

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT),
                                                         eq(List.of("/nativenet")));
  }

  @Test
  public void testStartOnlineGlobalGame() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);

    CompletableFuture<Process> exitFuture = new CompletableFuture<>();

    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);

    ArgumentCaptor<GameParameters> captor = ArgumentCaptor.forClass(GameParameters.class);
    verify(forgedAllianceLaunchService).launchOnlineGame(captor.capture(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), anyList());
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
    verify(desyncReportService).onGameEnded(uid);
    assertFalse(instance.isRunning());
    assertNull(instance.getRunningProcessId());
    assertNull(instance.getRunningGame());
  }

  @Test
  public void aGameEndedUnderAnotherAccountOffersNoDesyncReport() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);

    int playedBy = playerService.getCurrentPlayer().getId();
    instance.startOnlineGame(gameLaunchResponse);
    when(playerService.getCurrentPlayer()).thenReturn(
        PlayerInfoBuilder.create().defaultValues().id(playedBy + 1).get());
    exitFuture.complete(process);

    // The game's end was handled, the report alone was left out
    verify(replayServer).stop();
    verify(desyncReportService, never()).onGameEnded(anyInt());
  }

  @Test
  public void aGameEndedSignedOutOffersNoDesyncReport() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);
    when(playerService.getCurrentPlayer()).thenReturn(null);
    exitFuture.complete(process);

    verify(replayServer).stop();
    verify(desyncReportService, never()).onGameEnded(anyInt());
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
    verify(forgedAllianceLaunchService).launchOnlineGame(captor.capture(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), anyList());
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
    verify(forgedAllianceLaunchService).launchOnlineGame(captor.capture(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), anyList());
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

  private static final int WAIT_MILLIS = 5000;
  private static final Duration TIME_LEFT = Duration.ofMinutes(4);
  private static final int RETURN = 0;
  private static final int NOT_NOW = 1;
  private static final int GIVE_UP = 2;

  private final GameInfo match = GameInfoBuilder.create()
                                                .defaultValues()
                                                .status(GameStatus.PLAYING)
                                                .teams(Map.of(2, List.of(1), 3, List.of(2)))
                                                .get();

  /** The game made its offer, runs and crashes; gives the launch, which is done once the player has left for good. */
  private CompletableFuture<Void> crashInMatch() throws Exception {
    return crashInMatch(Optional.of(TIME_LEFT));
  }

  private CompletableFuture<Void> crashInMatch(Optional<Duration> timeLeft) throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    match.setId(gameLaunchResponse.getUid());
    lenient().when(gameService.observeByUid(anyInt())).thenReturn(ObservableConstant.valueOf(match));
    lenient().when(iceAdapter.canReturn()).thenReturn(true);
    if (timeLeft != null) {
      lenient().when(iceAdapter.returnTimeLeft()).thenReturn(timeLeft);
    }
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);

    CompletableFuture<Void> launch = instance.startOnlineGame(gameLaunchResponse);
    crash(process, exitFuture);
    return launch;
  }

  private void crash(Process crashing, CompletableFuture<Process> exitFuture) {
    lenient().when(crashing.exitValue()).thenReturn(-1);
    lenient().when(crashing.isAlive()).thenReturn(false);
    exitFuture.complete(crashing);
  }

  /** The game that comes back, running until the future completes. */
  private Process mockReturnedGame(CompletableFuture<Process> exitFuture) {
    Process returned = mock(Process.class);
    lenient().when(returned.isAlive()).thenReturn(true);
    lenient().when(returned.pid()).thenReturn(11L);
    lenient().when(returned.onExit()).thenReturn(exitFuture);
    lenient().when(iceAdapter.returnArguments()).thenReturn(List.of("/rejoin"));
    lenient().when(forgedAllianceLaunchService.returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList())).thenReturn(returned);
    return returned;
  }

  /** The return runs on other threads: the game's exit is watched first, and only then does the match no longer wait. */
  private void awaitPlaying(Process returned) throws Exception {
    verify(returned, timeout(WAIT_MILLIS).atLeastOnce()).onExit();
    long end = System.currentTimeMillis() + WAIT_MILLIS;
    while (instance.matchWaitingProperty().get() && System.currentTimeMillis() < end) {
      Thread.sleep(5);
    }
    assertFalse(instance.matchWaitingProperty().get());
  }

  private ImmediateNotification askedQuestion() {
    ArgumentCaptor<ImmediateNotification> captor = ArgumentCaptor.forClass(ImmediateNotification.class);
    verify(notificationService).addNotification(captor.capture());
    return captor.getValue();
  }

  private void assertSeatHeld() {
    assertTrue(instance.isRunning());
    assertTrue(instance.matchWaitingProperty().get());
    assertNotNull(instance.getRunningGame());
    verify(fafServerAccessor, never()).notifyGameEnded();
    verify(iceAdapter, never()).stop();
    verify(replayServer, never()).stop();
    verify(desyncReportService, never()).onGameEnded(anyInt());
  }

  private void assertSeatGivenUpOnce() {
    assertFalse(instance.isRunning());
    assertFalse(instance.matchWaitingProperty().get());
    assertNull(instance.getRunningGame());
    verify(fafServerAccessor).notifyGameEnded();
    verify(iceAdapter).stop();
    verify(replayServer).stop();
    verify(desyncReportService).onGameEnded(anyInt());
  }

  @Test
  public void aCrashInAMatchThatWaitsHoldsTheSeatAndAsks() throws Exception {
    CompletableFuture<Void> launch = crashInMatch();

    assertSeatHeld();
    assertFalse(launch.isDone());
    assertEquals(3, askedQuestion().actions().size());
    verify(forgedAllianceLaunchService, never()).returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList());
    Instant waitsUntil = instance.matchWaitsUntilProperty().get();
    Duration timeLeft = Duration.between(Instant.now(), waitsUntil);
    assertTrue(timeLeft.compareTo(TIME_LEFT) <= 0 && timeLeft.compareTo(TIME_LEFT.minusMinutes(1)) > 0);
    verify(timeService).asShortTime(waitsUntil);
  }

  @Test
  public void aMatchWithoutATimeLimitHoldsTheSeatForFiveMinutes() throws Exception {
    crashInMatch(Optional.empty());

    assertSeatHeld();
    Instant waitsUntil = instance.matchWaitsUntilProperty().get();
    Duration timeLeft = Duration.between(Instant.now(), waitsUntil);
    assertTrue(timeLeft.compareTo(Duration.ofMinutes(5)) <= 0 && timeLeft.compareTo(Duration.ofMinutes(4)) > 0);
    verify(timeService).asShortTime(waitsUntil);
  }

  @Test
  public void aCrashWithNoTimeLeftEndsTheGame() throws Exception {
    CompletableFuture<Process> returnedExit = new CompletableFuture<>();
    Process returned = mockReturnedGame(returnedExit);
    CompletableFuture<Void> launch = crashInMatch();
    instance.returnToMatch();
    awaitPlaying(returned);
    when(iceAdapter.canReturn()).thenReturn(false);

    crash(returned, returnedExit);

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertSeatGivenUpOnce();
    verify(i18n).get(eq("game.crash"), any(), any());
  }

  @Test
  public void aCleanExitInAMatchThatCouldBeReturnedToEndsTheGame() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    lenient().when(iceAdapter.canReturn()).thenReturn(true);
    lenient().when(iceAdapter.returnTimeLeft()).thenReturn(Optional.of(TIME_LEFT));
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);
    exitFuture.complete(process);

    assertSeatGivenUpOnce();
    verify(notificationService, never()).addNotification(any(ImmediateNotification.class));
  }

  @Test
  public void aCrashWithoutAnOfferEndsTheGameWithTheCrashMessage() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);

    instance.startOnlineGame(gameLaunchResponse);
    crash(process, exitFuture);

    assertSeatGivenUpOnce();
    assertEquals(2, askedQuestion().actions().size());
    verify(i18n).get(eq("game.crash"), any(), any());
  }

  @Test
  public void returnStartsTheGameAgainInTheSameMatch() throws Exception {
    CompletableFuture<Process> returnedExit = new CompletableFuture<>();
    Process returned = mockReturnedGame(returnedExit);
    CompletableFuture<Void> launch = crashInMatch();
    ImmediateNotification question = askedQuestion();

    question.actions().get(RETURN).run();

    ArgumentCaptor<GameParameters> parameters = ArgumentCaptor.forClass(GameParameters.class);
    verify(forgedAllianceLaunchService, timeout(WAIT_MILLIS)).returnToOnlineGame(eq(currentPlayer.get()),
                                                                                 parameters.capture(), eq(GPG_PORT),
                                                                                 eq(LOCAL_REPLAY_PORT),
                                                                                 eq(List.of("/rejoin")));
    assertEquals(match.getId(), parameters.getValue().uid());
    awaitPlaying(returned);
    verify(notificationService).removeNotification(question);
    verify(fafServerAccessor, times(2)).setPingIntervalSeconds(5);
    assertEquals(11L, instance.getRunningProcessId());
    assertFalse(instance.matchWaitingProperty().get());
    assertTrue(instance.isRunning());
    verify(fafServerAccessor, never()).notifyGameEnded();
    verify(iceAdapter, never()).stop();

    returnedExit.complete(returned);

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertSeatGivenUpOnce();
  }

  /** The player returns, and the game that was started for it ends normally with this in its log. */
  private void endReturnedGame(String logFileContent) throws Exception {
    notificationPrefs.setAfterGameReviewEnabled(true);
    CompletableFuture<Process> returnedExit = new CompletableFuture<>();
    Process returned = mockReturnedGame(returnedExit);
    CompletableFuture<Void> launch = crashInMatch();
    instance.returnToMatch();
    awaitPlaying(returned);
    Path logFile = Files.writeString(logDirectory.resolve("game_1_1_return1.log"), logFileContent);
    when(loggingService.getMostRecentGameLogFile()).thenReturn(Optional.of(logFile));

    returnedExit.complete(returned);

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertSeatGivenUpOnce();
  }

  @Test
  public void aRefusedReturnTellsTheGamesReason() throws Exception {
    endReturnedGame("""
                    info: REJOIN: screen says connecting
                    warning: REJOIN: refused: The others went on without you.
                    info: Exiting
                    """);

    verify(notificationService).addImmediateWarnNotification("game.return.refused", match.getTitle(),
                                                             "The others went on without you.");
    verify(notificationService, never()).addNotification(any(PersistentNotification.class));
  }

  @Test
  public void aReturnThatFailedWithoutAReasonIsTold() throws Exception {
    endReturnedGame("info: REJOIN: screen says connecting\n");

    verify(notificationService).addImmediateWarnNotification("game.return.failed", match.getTitle());
    verify(notificationService, never()).addNotification(any(PersistentNotification.class));
  }

  @Test
  public void aReturnedGameThatEndsIsReviewed() throws Exception {
    endReturnedGame(
        "info: REJOIN: caught up: recording to beat 900, local client queued to beat 905 (cut at 880)\n");

    verify(i18n).get("game.ended", match.getTitle());
    verify(notificationService).addNotification(any(PersistentNotification.class));
    verify(notificationService, never()).addImmediateWarnNotification(any(), any());
  }

  @Test
  public void aReturnedGameThatCrashesAsksAgain() throws Exception {
    CompletableFuture<Process> returnedExit = new CompletableFuture<>();
    Process returned = mockReturnedGame(returnedExit);
    crashInMatch();
    instance.returnToMatch();
    awaitPlaying(returned);

    crash(returned, returnedExit);

    verify(notificationService, timeout(WAIT_MILLIS).times(2)).addNotification(any(ImmediateNotification.class));
    assertSeatHeld();

    instance.giveUpMatch();

    assertSeatGivenUpOnce();
  }

  /** The player returns, but that game isn't let in, says that another try may work and ends normally. */
  private void failReturn() throws Exception {
    CompletableFuture<Process> returnedExit = new CompletableFuture<>();
    Process returned = mockReturnedGame(returnedExit);
    instance.returnToMatch();
    awaitPlaying(returned);
    when(iceAdapter.returnRetryReason()).thenReturn(Optional.of("Not every player answered."));
    returnedExit.complete(returned);
  }

  private List<ImmediateNotification> askedQuestions(int count) {
    ArgumentCaptor<ImmediateNotification> captor = ArgumentCaptor.forClass(ImmediateNotification.class);
    verify(notificationService, timeout(WAIT_MILLIS).times(count)).addNotification(captor.capture());
    return captor.getAllValues();
  }

  @Test
  public void aReturnThatMayWorkLaterKeepsTheSeatAndAsksAgainWithTheReason() throws Exception {
    lenient().when(i18n.get(eq("game.return.message"), any())).thenReturn("still running");
    crashInMatch(Optional.empty());

    failReturn();

    ImmediateNotification question = askedQuestions(2).getLast();
    assertSeatHeld();
    assertEquals("Not every player answered.\n\nstill running", question.text());
    assertEquals(3, question.actions().size());
    verify(i18n).get("game.return.failedTitle");
    verify(notificationService, never()).addImmediateWarnNotification(any(), any());

    question.actions().get(GIVE_UP).run();

    assertSeatGivenUpOnce();
  }

  @Test
  public void aFailedReturnWithNoTimeLeftEndsTheGameWithTheReason() throws Exception {
    CompletableFuture<Void> launch = crashInMatch();
    Path logFile = Files.writeString(logDirectory.resolve("game_1_1_return1.log"),
                                     "warning: REJOIN: refused: Not every player answered.\n");
    when(loggingService.getMostRecentGameLogFile()).thenReturn(Optional.of(logFile));
    when(iceAdapter.canReturn()).thenReturn(false);

    failReturn();

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertSeatGivenUpOnce();
    askedQuestions(1);
    verify(notificationService).addImmediateWarnNotification("game.return.refused", match.getTitle(),
                                                             "Not every player answered.");
  }

  @Test
  public void aCrashDuringTheSecondTryAsksLikeAnyCrash() throws Exception {
    crashInMatch();
    failReturn();
    askedQuestions(2);
    CompletableFuture<Process> secondExit = new CompletableFuture<>();
    Process second = mockReturnedGame(secondExit);
    instance.returnToMatch();
    awaitPlaying(second);
    when(iceAdapter.returnRetryReason()).thenReturn(Optional.empty());

    crash(second, secondExit);

    askedQuestions(3);
    assertSeatHeld();
    verify(i18n, times(2)).get("game.return.title");
    verify(i18n).get("game.return.failedTitle");
    verify(forgedAllianceLaunchService, times(2)).returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList());
  }

  @Test
  public void notNowKeepsTheSeatAndThePlayerCanStillReturn() throws Exception {
    Process returned = mockReturnedGame(new CompletableFuture<>());
    crashInMatch();

    askedQuestion().actions().get(NOT_NOW).run();

    assertSeatHeld();

    instance.returnToMatch();

    verify(returned, timeout(WAIT_MILLIS).atLeastOnce()).onExit();
    verify(fafServerAccessor, never()).notifyGameEnded();
  }

  @Test
  public void theQuestionIsShownAgainOnlyWhileAMatchWaits() throws Exception {
    assertFalse(instance.askAboutWaitingMatch());
    crashInMatch();
    ImmediateNotification question = askedQuestion();

    assertTrue(instance.askAboutWaitingMatch());

    verify(notificationService, times(2)).addNotification(question);
    instance.giveUpMatch();
    assertFalse(instance.askAboutWaitingMatch());
  }

  @Test
  public void givingUpEndsTheGameOnce() throws Exception {
    CompletableFuture<Void> launch = crashInMatch();

    askedQuestion().actions().get(GIVE_UP).run();
    instance.giveUpMatch();
    instance.returnToMatch();
    instance.onClientClosing();

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertSeatGivenUpOnce();
    verify(forgedAllianceLaunchService, never()).returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList());
  }

  @Test
  public void closingTheClientGivesTheSeatUpBeforeItReturns() throws Exception {
    crashInMatch();

    instance.onClientClosing();

    assertSeatGivenUpOnce();
  }

  @Test
  public void signingOutGivesTheSeatUp() throws Exception {
    crashInMatch();

    currentPlayer.set(null);
    instance.returnToMatch();

    assertSeatGivenUpOnce();
    verify(forgedAllianceLaunchService, never()).returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList());
  }

  @Test
  public void aReturnAsItsPlayerSignsOutStartsNoGame() throws Exception {
    CompletableFuture<Void> launch = crashInMatch();
    when(playerService.getCurrentPlayer()).thenReturn(null);

    instance.returnToMatch();

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    verify(forgedAllianceLaunchService, never()).returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList());
    verify(fafServerAccessor).notifyGameEnded();
  }

  @Test
  public void signingOutJustBeforeTheMatchWaitsGivesTheSeatUp() throws Exception {
    when(playerService.getCurrentPlayer()).thenAnswer(_ -> currentPlayer.get());
    // Asked once the player has been checked and before the match waits
    when(iceAdapter.returnTimeLeft()).thenAnswer(_ -> {
      currentPlayer.set(null);
      return Optional.of(TIME_LEFT);
    });

    CompletableFuture<Void> launch = crashInMatch(null);

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertFalse(instance.isRunning());
    assertFalse(instance.matchWaitingProperty().get());
    verify(fafServerAccessor).notifyGameEnded();
    verify(notificationService, never()).addNotification(any(ImmediateNotification.class));
  }

  @Test
  public void aGameThatCrashesAfterItsPlayerSignedOutHoldsNoSeat() throws Exception {
    GameLaunchResponse gameLaunchResponse = GameLaunchMessageBuilder.create().defaultValues().get();
    mockStartGameProcess(gameLaunchResponse);
    lenient().when(iceAdapter.canReturn()).thenReturn(true);
    CompletableFuture<Process> exitFuture = new CompletableFuture<>();
    when(process.onExit()).thenReturn(exitFuture);
    instance.startOnlineGame(gameLaunchResponse);
    when(playerService.getCurrentPlayer()).thenReturn(null);

    crash(process, exitFuture);

    assertFalse(instance.isRunning());
    assertFalse(instance.matchWaitingProperty().get());
    verify(fafServerAccessor).notifyGameEnded();
  }

  @Test
  public void theSamePlayerSignedInAgainKeepsTheSeat() throws Exception {
    crashInMatch();

    currentPlayer.set(PlayerInfoBuilder.create().defaultValues().get());

    assertSeatHeld();
  }

  @Test
  public void closingTheClientWhileTheGameRunsTellsTheServerNothing() throws Exception {
    mockStartGameProcess(GameLaunchMessageBuilder.create().defaultValues().get());
    instance.startOnlineGame(GameLaunchMessageBuilder.create().defaultValues().get());

    instance.onClientClosing();

    assertTrue(instance.isRunning());
    verify(fafServerAccessor, never()).notifyGameEnded();
  }

  @Test
  public void theSeatIsGivenUpWhenTheMatchCloses() throws Exception {
    crashInMatch();
    ImmediateNotification question = askedQuestion();

    match.setStatus(GameStatus.CLOSED);

    assertSeatGivenUpOnce();
    verify(notificationService).removeNotification(question);
    verify(notificationService).addNotification(any(PersistentNotification.class));
    verify(i18n).get("game.return.matchOver", match.getTitle());
  }

  @Test
  public void theSeatIsGivenUpWhenEveryoneElseHasLeft() throws Exception {
    match.setTeams(Map.of(2, List.of(1), 3, List.of(2, 3)));
    crashInMatch();

    match.setTeams(Map.of(2, List.of(1), 3, List.of(3)));
    assertSeatHeld();

    match.setTeams(Map.of(2, List.of(1)));
    assertSeatGivenUpOnce();
    verify(i18n).get("game.return.matchOver", match.getTitle());
  }

  @Test
  public void aMatchThatIsOverWhenTheGameCrashesIsNotAskedAbout() throws Exception {
    match.setTeams(Map.of(2, List.of(1)));

    crashInMatch();

    assertSeatGivenUpOnce();
    verify(notificationService, never()).addNotification(any(ImmediateNotification.class));
  }

  @Test
  public void theSeatIsGivenUpAfterAWhile() throws Exception {
    crashInMatch(Optional.of(Duration.ofMillis(200))).get(WAIT_MILLIS, TimeUnit.MILLISECONDS);

    assertSeatGivenUpOnce();
    verify(notificationService, timeout(WAIT_MILLIS)).addNotification(any(PersistentNotification.class));
    verify(i18n).get("game.return.tooLate", match.getTitle());
  }

  @Test
  public void aKillWhileTheMatchWaitsGivesTheSeatUp() throws Exception {
    crashInMatch();

    testNoticePublisher.next(new NoticeInfo("kill", "test"));

    assertSeatGivenUpOnce();
    verify(forgedAllianceLaunchService, never()).returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList());
  }

  @Test
  public void aKillWhileTheGameStartsAgainStopsIt() throws Exception {
    Process returned = mockReturnedGame(new CompletableFuture<>());
    when(forgedAllianceLaunchService.returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList())).thenAnswer(_ -> {
      testNoticePublisher.next(new NoticeInfo("kill", "test"));
      return returned;
    });
    crashInMatch();

    instance.returnToMatch();

    verify(returned, timeout(WAIT_MILLIS)).destroy();
  }

  @Test
  public void aGameThatCantBeStartedAgainGivesTheSeatUp() throws Exception {
    mockReturnedGame(new CompletableFuture<>());
    when(forgedAllianceLaunchService.returnToOnlineGame(any(), any(), anyInt(), anyInt(), anyList())).thenThrow(
        new IllegalStateException("no exe"));
    CompletableFuture<Void> launch = crashInMatch();

    instance.returnToMatch();

    launch.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    assertSeatGivenUpOnce();
    verify(notificationService).addImmediateErrorNotification(any(IllegalStateException.class),
                                                              eq("game.start.couldNotStart"));
  }

  @Test
  public void hostJoinAndSearchWhileAMatchWaitsAskAboutItAgain() throws Exception {
    crashInMatch();
    ImmediateNotification question = askedQuestion();

    instance.host(NewGameInfoBuilder.create().defaultValues().get());
    instance.join(GameInfoBuilder.create().defaultValues().get());
    instance.startSearchMatchmaker();

    assertSeatHeld();
    verify(notificationService, times(4)).addNotification(question);
    verify(notificationService, never()).addImmediateWarnNotification(any());
    verify(fafServerAccessor, never()).requestHostGame(any());
    verify(fafServerAccessor, never()).requestJoinGame(anyInt(), any());
    verify(fafServerAccessor, never()).startSearchMatchmaker();
  }

  @Test
  public void aReconnectWhileAMatchWaitsRestoresTheGameSession() throws Exception {
    SimpleObjectProperty<ConnectionState> connectionState = new SimpleObjectProperty<>(ConnectionState.CONNECTED);
    when(fafServerAccessor.connectionStateProperty()).thenReturn(connectionState);
    instance.afterPropertiesSet();
    crashInMatch();

    connectionState.set(ConnectionState.DISCONNECTED);
    connectionState.set(ConnectionState.CONNECTED);

    verify(fafServerAccessor).restoreGameSession(match.getId());
  }

  @Test
  public void aMatchThatEndedWhileTheClientWasOfflineEndsTheQuestion() throws Exception {
    crashInMatch();

    testNoticePublisher.next(new NoticeInfo("info", "Something else the server says"));
    assertSeatHeld();

    testNoticePublisher.next(new NoticeInfo("warning", "The game you were connected to no longer exists"));

    assertSeatGivenUpOnce();
    verify(i18n).get("game.return.matchOver", match.getTitle());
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

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), eq(GPG_PORT), eq(LOCAL_REPLAY_PORT), anyList());
  }

  @Test
  public void testHostGameWhileRunning() throws Exception {
    NewGameInfo newGameInfo = NewGameInfoBuilder.create().defaultValues().get();
    mockHostGame(newGameInfo);
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.host(newGameInfo);
    instance.host(newGameInfo);

    verify(notificationService).addImmediateWarnNotification(anyString());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
  }

  @Test
  public void testStartSearchWhileRunning() throws Exception {
    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());
    when(process.onExit()).thenReturn(new CompletableFuture<>());

    instance.startSearchMatchmaker();
    instance.startSearchMatchmaker();

    verify(notificationService).addImmediateWarnNotification(anyString());
    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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

    verify(forgedAllianceLaunchService).launchOnlineGame(any(), anyInt(), anyInt(), anyList());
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

    mockMatchmakerGame(GameLaunchMessageBuilder.create().defaultValues().get());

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
