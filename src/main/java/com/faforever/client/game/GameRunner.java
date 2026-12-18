package com.faforever.client.game;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.domain.api.Division;
import com.faforever.client.domain.api.LeagueEntry;
import com.faforever.client.domain.api.MapVersion;
import com.faforever.client.domain.server.GameInfo;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.exception.NotifiableException;
import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.fa.GameParameters;
import com.faforever.client.fa.GameParameters.League;
import com.faforever.client.fa.relay.ice.CoturnService;
import com.faforever.client.fa.relay.ice.IceAdapter;
import com.faforever.client.featuredmod.FeaturedModService;
import com.faforever.client.fx.FxApplicationThreadExecutor;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.i18n.I18n;
import com.faforever.client.leaderboard.LeaderboardService;
import com.faforever.client.logging.LoggingService;
import com.faforever.client.logging.analysis.LogAnalyzerService;
import com.faforever.client.main.event.ShowReplayEvent;
import com.faforever.client.map.MapService;
import com.faforever.client.mapstruct.GameMapper;
import com.faforever.client.mod.ModService;
import com.faforever.client.navigation.NavigationHandler;
import com.faforever.client.net.ConnectionState;
import com.faforever.client.notification.Action;
import com.faforever.client.notification.DismissAction;
import com.faforever.client.notification.ImmediateNotification;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.notification.ServerNotification;
import com.faforever.client.notification.Severity;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.NotificationPrefs;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.replay.ReplayServer;
import com.faforever.client.task.TaskService;
import com.faforever.client.theme.UiService;
import com.faforever.client.ui.StageHolder;
import com.faforever.client.util.ConcurrentUtil;
import com.faforever.client.util.MaskPatternLayout;
import com.faforever.client.util.RatingUtil;
import com.faforever.commons.lobby.GameJoinFailedException;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.NoticeInfo;
import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.Nullable;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.layout.Region;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static com.faforever.client.game.KnownFeaturedMod.FAF;
import static com.faforever.client.game.KnownFeaturedMod.TUTORIALS;
import static com.faforever.client.notification.Severity.WARN;
import static java.util.concurrent.CompletableFuture.completedFuture;

/**
 * Downloads necessary maps, mods and updates before starting
 */
@Lazy
@Service
@Slf4j
@RequiredArgsConstructor
public class GameRunner implements InitializingBean {

  // For the API requests a launch waits for, which have no timeout of their own: without one, a hung request would hold
  // every later game back, as a game starts only once the one before it is over.
  private static final Duration API_REQUEST_TIMEOUT = Duration.ofMinutes(1);

  private final FafServerAccessor fafServerAccessor;
  private final ForgedAllianceLaunchService forgedAllianceLaunchService;
  private final CoturnService coturnService;
  private final MapService mapService;
  private final PreferencesService preferencesService;
  private final LoggingService loggingService;
  private final LeaderboardService leaderboardService;
  private final NotificationService notificationService;
  private final UiService uiService;
  private final I18n i18n;
  private final PlayerService playerService;
  private final IceAdapter iceAdapter;
  private final ModService modService;
  private final FeaturedModService featuredModService;
  private final PlatformService platformService;
  private final GameService gameService;
  private final ReplayServer replayServer;
  private final OperatingSystem operatingSystem;
  private final ClientProperties clientProperties;
  private final GameMapper gameMapper;
  private final GamePathHandler gamePathHandler;
  private final NavigationHandler navigationHandler;
  private final NotificationPrefs notificationPrefs;
  private final FxApplicationThreadExecutor fxApplicationThreadExecutor;
  private final LogAnalyzerService logAnalyzerService;
  private final TaskService taskService;

  private final MaskPatternLayout logMasker = new MaskPatternLayout();
  private final SimpleObjectProperty<Integer> runningGameId = new SimpleObjectProperty<>();
  private final ObjectProperty<Process> process = new SimpleObjectProperty<>();

  private final ReadOnlyObjectWrapper<GameInfo> runningGame = new ReadOnlyObjectWrapper<>();
  private final ReadOnlyBooleanWrapper running = new ReadOnlyBooleanWrapper();
  private final ReadOnlyObjectWrapper<Long> pid = new ReadOnlyObjectWrapper<>();

  private CompletableFuture<Void> matchmakerFuture;
  // Read off the FX thread when a match arrives.
  private volatile CompletableFuture<Void> customGameFuture;
  // The last featured-mod update; each update starts after the one before it has settled, so no two write the shared
  // game files at once, also when the request that started one was cancelled meanwhile. Guarded by fileUpdateLock.
  private final Object fileUpdateLock = new Object();
  private CompletableFuture<Void> lastFileUpdate = completedFuture(null);
  private volatile boolean gameKilled;
  // The online launch, from its launch response until its cleanup is over: the one game slot, and how that launch
  // and its game are ended, also before the client knows the game as running. Launch requests aren't exclusive while
  // they wait for the server: two host or join requests get the same response, and a matchmaker match or a late answer
  // to an earlier request can arrive while another game is starting or running. The game and its network start once:
  // a second start would replace the first game's network choice and close its connection.
  private final AtomicReference<PendingLaunch> pendingLaunch = new AtomicReference<>();
  // The latest host or join request and matchmaker search; an older one stops before it is sent.
  private final AtomicInteger customRequests = new AtomicInteger();
  private final AtomicInteger searches = new AtomicInteger();

  /**
   * An online launch: what it waits for before it starts the game, and the end of the whole launch, its cleanup
   * included. Ending it and starting its game take the same lock, so an end either keeps the game from starting or
   * stops it.
   */
  private static final class PendingLaunch {
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final CompletableFuture<Void> networksStarted = new CompletableFuture<>();
    // Its network starts and its game file preparation have settled, whether they succeeded or not.
    private final CompletableFuture<Void> workSettled = new CompletableFuture<>();
    private final CompletableFuture<Void> finished;
    // An online game, the only kind a kill notice from the server ends before its game runs.
    private final boolean online;
    // A matchmaker game, the only kind that cancelling the matchmaker search ends.
    private final boolean matchmade;
    // Guarded by this.
    private Throwable endedBy;
    private Process game;

    PendingLaunch(boolean online, boolean matchmade, CompletableFuture<Void> finished) {
      this.online = online;
      this.matchmade = matchmade;
      this.finished = finished;
    }

    /**
     * Fails the launch once its network starts and file preparation have settled, so a later launch can't overlap them,
     * and its game doesn't start; or, when that game has started, stops it. Returns whether it stopped a running game.
     */
    synchronized boolean end(Throwable reason, Runnable beforeStoppingGame) {
      if (endedBy != null) {
        return false;
      }
      endedBy = reason;
      if (game == null) {
        workSettled.whenComplete((_, _) -> ready.completeExceptionally(reason));
        return false;
      }
      if (!game.isAlive()) {
        return false;
      }
      beforeStoppingGame.run();
      game.destroy();
      return true;
    }

    synchronized boolean hasGame() {
      return game != null;
    }

    synchronized boolean ended() {
      return endedBy != null;
    }

    synchronized boolean started(Process process) {
      return game == process;
    }

    /** Starts the game, unless the launch was ended; ending it from now on stops that game. */
    synchronized Process startGame(Supplier<Process> start) {
      if (endedBy != null) {
        throw new CancellationException(endedBy.getMessage());
      }
      game = start.get();
      return game;
    }
  }

  @Override
  public void afterPropertiesSet() {
    runningGame.bind(runningGameId.flatMap(gameService::observeByUid));

    running.bind(process.flatMap(process -> {
      BooleanProperty isAlive = new SimpleBooleanProperty(process.isAlive());
      process.onExit().thenRunAsync(() -> isAlive.set(false), fxApplicationThreadExecutor);
      return isAlive;
    }));

    pid.bind(process.flatMap(process -> {
      ObjectProperty<Long> pid = new SimpleObjectProperty<>(process.isAlive() ? process.pid() : null);
      process.onExit().thenRunAsync(() -> pid.set(null), fxApplicationThreadExecutor);
      return pid;
    }));

    fafServerAccessor.getEvents(NoticeInfo.class)
                     .filter(notice -> Objects.equals(notice.getStyle(), "kill"))
                     .doOnNext(_ -> {
                       log.info("Game close requested by server");
                       String linksRules = clientProperties.getLinks().get("linksRules");
                       ImmediateNotification notification = new ImmediateNotification(i18n.get("game.kicked.title"),
                                                                                      i18n.get("game.kicked.message",
                                                                                               linksRules), WARN,
                                                                                      List.of(new DismissAction(i18n)));
                       notificationService.addNotification(notification);
                       killGame("the server ended the game");
                     })
                     .doOnError(throwable -> log.error("Error processing notice", throwable))
                     .retry()
                     .subscribe();


    fafServerAccessor.connectionStateProperty().subscribe((oldState, newState) -> {
      if (isRunning() && newState == ConnectionState.CONNECTED && oldState != ConnectionState.CONNECTED) {
        fafServerAccessor.restoreGameSession(runningGameId.get());
      }
    });
  }

  public ReadOnlyBooleanProperty runningProperty() {
    return running.getReadOnlyProperty();
  }

  /** A launch response that arrived while a game was being started or played; it starts nothing. */
  static final class GameAlreadyStartingException extends IllegalStateException {
    GameAlreadyStartingException(int uid) {
      super("A game is already being started or played, not starting game " + uid);
    }
  }

  @VisibleForTesting
  CompletableFuture<Void> startOnlineGame(GameLaunchResponse gameLaunchResponse) {
    return startOnlineGame(gameLaunchResponse, () -> completedFuture(null));
  }

  /** Starts the game of a launch response; {@code preparation} runs once this launch holds the game slot. */
  private CompletableFuture<Void> startOnlineGame(GameLaunchResponse gameLaunchResponse,
                                                  Supplier<CompletableFuture<Void>> preparation) {
    CompletableFuture<Void> finished = new CompletableFuture<>();
    PendingLaunch pending = new PendingLaunch(true, gameLaunchResponse.getGameType() == GameType.MATCHMAKER, finished);
    // Taking the slot publishes the launch in the same step, so ending it is never lost.
    if (!pendingLaunch.compareAndSet(null, pending)) {
      GameAlreadyStartingException refused = new GameAlreadyStartingException(gameLaunchResponse.getUid());
      log.info(refused.getMessage());
      return CompletableFuture.failedFuture(refused);
    }
    CompletableFuture<Void> started = null;
    CompletableFuture<Void> game;
    try {
      started = preparation.get();
      game = launchGame(gameLaunchResponse, pending, started);
    } catch (RuntimeException e) {
      // A preparation that started keeps the slot until it settles, so no other launch prepares under it.
      CompletableFuture<Void> settled = started == null ? completedFuture(null) : started.handle((_, _) -> null);
      settled.whenComplete((_, _) -> {
        pending.networksStarted.complete(null);
        pending.workSettled.complete(null);
        pendingLaunch.compareAndSet(pending, null);
        finished.complete(null);
      });
      throw e;
    }
    return game.whenComplete((_, _) -> {
      pendingLaunch.compareAndSet(pending, null);
      finished.complete(null);
    });
  }

  private CompletableFuture<Void> launchGame(GameLaunchResponse gameLaunchResponse, PendingLaunch pending,
                                             CompletableFuture<Void> preparation) {
    int uid = gameLaunchResponse.getUid();
    String leaderboard = gameLaunchResponse.getLeaderboard();
    boolean hasLeague = leaderboard == null || "global".equals(leaderboard);

    String mapFolderName = gameLaunchResponse.getMapName();
    CompletableFuture<Void> downloadMapFuture = mapFolderName == null ? completedFuture(
        null) : mapService.downloadIfNecessary(mapFolderName).toFuture();

    CompletableFuture<League> loadLeagueInfoFuture = hasLeague ? completedFuture(null) : taskService.submitFutureTask(
        "league.loadInfo", () -> getDivisionInfo(leaderboard).toFuture());
    CompletableFuture<Integer> runReplayServerFuture = taskService.submitFutureTask("replayServer.connecting",
                                                                                    () -> replayServer.start(uid));
    // The network type is chosen from the game executable, which the preparation can replace. A launch ended
    // meanwhile doesn't start it.
    CompletableFuture<Integer> runIceAdapterFuture = preparation.thenCompose(_ -> {
      if (pending.ended()) {
        return CompletableFuture.failedFuture(new CancellationException("The game launch was ended"));
      }
      return taskService.submitFutureTask("iceAdapter.connecting", () -> startIceAdapter(uid));
    });

    CompletableFuture<Void> networksStarted = pending.networksStarted;
    CompletableFuture.allOf(runReplayServerFuture, runIceAdapterFuture).whenComplete((_, failure) -> {
      if (failure == null) {
        networksStarted.complete(null);
      } else {
        networksStarted.completeExceptionally(failure);
      }
    });
    CompletableFuture.allOf(networksStarted, preparation).whenComplete((_, _) -> pending.workSettled.complete(null));
    CompletableFuture<Void> ready = pending.ready;
    CompletableFuture.allOf(preparation, downloadMapFuture, loadLeagueInfoFuture, runReplayServerFuture,
                            runIceAdapterFuture)
                     .whenComplete((_, failure) -> {
                       if (failure == null) {
                         ready.complete(null);
                       } else {
                         ready.completeExceptionally(failure);
                       }
                     });
    // A failed network start or preparation ends the launch without waiting for the map download.
    preparation.whenComplete((_, failure) -> {
      if (failure != null) {
        pending.end(failure, () -> gameKilled = true);
      }
    });
    networksStarted.whenComplete((_, failure) -> {
      if (failure != null) {
        pending.end(failure, () -> gameKilled = true);
      }
    });

    return ready.thenApply(_ -> gameMapper.map(gameLaunchResponse, loadLeagueInfoFuture.join()))
                .thenApply(parameters -> pending.startGame(
                    () -> launchOnlineGame(parameters, runIceAdapterFuture.join(), runReplayServerFuture.join())))
                .whenCompleteAsync((process, _) -> {
                  if (process != null) {
                    this.process.set(process);
                    runningGameId.set(uid);
                  }
                }, fxApplicationThreadExecutor)
                .thenCompose(Process::onExit)
                .thenAccept(this::handleTermination)
                .whenComplete((_, _) -> {
                  iceAdapter.stop();
                  replayServer.stop();
                  fafServerAccessor.notifyGameEnded();
                })
                .whenCompleteAsync((_, _) -> {
                  process.set(null);
                  runningGameId.set(null);
                }, fxApplicationThreadExecutor);
  }

  /**
   * Ends the online launch, when another game replaces it, the server ends it or the matchmaker search is cancelled.
   * Completes when that launch is over, its network starts and cleanup included.
   */
  private CompletableFuture<Void> endPendingLaunch(String reason) {
    PendingLaunch pending = pendingLaunch.get();
    if (pending == null) {
      return completedFuture(null);
    }
    endLaunch(pending, reason);
    return pending.finished;
  }

  private boolean endLaunch(PendingLaunch pending, String reason) {
    log.info("Ending the game launch: {}", reason);
    // A game it has started is stopped as killed, so its exit isn't reported as a crash.
    return pending.end(new CancellationException(reason), () -> gameKilled = true);
  }

  @VisibleForTesting
  CompletableFuture<Void> prepareAndLaunchGameWhenReady(String featuredModName, Set<String> simModUids,
                                                        @Nullable String mapFolderName,
                                                        Supplier<CompletableFuture<GameLaunchResponse>> gameLaunchSupplier) {
    CompletableFuture<Void> updateFeaturedModFuture = updateGameFiles(featuredModName);

    CompletableFuture<Void> installSimModsFuture = simModUids.isEmpty() ? completedFuture(
        null) : modService.downloadAndEnableMods(simModUids).toFuture();
    CompletableFuture<Void> downloadMapFuture = mapFolderName == null || mapFolderName.isBlank() ? completedFuture(
        null) : mapService.downloadIfNecessary(mapFolderName).toFuture();
    return CompletableFuture.allOf(updateFeaturedModFuture, installSimModsFuture, downloadMapFuture)
                            .thenCompose(_ -> gameLaunchSupplier.get())
                            .thenCompose(this::startOnlineGame);
  }

  public void host(NewGameInfo newGameInfo) {
    int request = customRequests.incrementAndGet();
    if (customGameFuture != null) {
      customGameFuture.cancel(true);
    }

    if (isRunning()) {
      log.info("Game is running, ignoring host request");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return;
    }

    if (!preferencesService.hasValidGamePath()) {
      gamePathHandler.chooseAndValidateGameDirectory().thenRun(() -> host(newGameInfo));
      return;
    }

    if (waitingForMatchMakerGame()) {
      notificationService.addImmediateWarnNotification("teammatchmaking.notification.customAlreadyInQueue.message");
      return;
    }

    // The replaced launch is over, and the server told, before this game is asked for.
    customGameFuture = endPendingLaunch("another game is being hosted").thenCompose(_ -> {
      requireLatestCustomRequest(request);
      return prepareAndLaunchGameWhenReady(newGameInfo.featuredModName(), newGameInfo.simMods(), newGameInfo.map(),
                                           () -> {
                                             requireLatestCustomRequest(request);
                                             return fafServerAccessor.requestHostGame(newGameInfo)
                                                                     .orTimeout(2, TimeUnit.MINUTES);
                                           });
    }).exceptionally(
        throwable -> {
          throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
          log.error("Game could not be hosted", throwable);
          switch (throwable) {
            case NotifiableException notifiableException ->
                notificationService.addErrorNotification(notifiableException);
            case CancellationException e -> log.info("Hosting Game cancelled");
            case GameAlreadyStartingException e -> log.info("Hosted game not started: {}", e.getMessage());
            case null, default -> notificationService.addImmediateErrorNotification(throwable, "game.create.failed");
          }
          return null;
        });
  }

  public void join(GameInfo gameInfo) {
    join(gameInfo, null, false);
  }

  private void join(GameInfo game, String password, boolean ignoreRating) {
    int request = customRequests.incrementAndGet();
    if (customGameFuture != null) {
      customGameFuture.cancel(true);
    }

    if (isRunning()) {
      log.info("Game is running, ignoring join request");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return;
    }

    if (!preferencesService.hasValidGamePath()) {
      gamePathHandler.chooseAndValidateGameDirectory().thenRun(() -> join(game, password, ignoreRating));
      return;
    }

    if (waitingForMatchMakerGame()) {
      notificationService.addImmediateWarnNotification("teammatchmaking.notification.customAlreadyInQueue.message");
      return;
    }

    PlayerInfo currentPlayer = playerService.getCurrentPlayer();
    int playerRating = RatingUtil.getRoundedLeaderboardRating(currentPlayer, game.getLeaderboard());

    boolean minRatingViolated = game.getRatingMin() != null && playerRating < game.getRatingMin();
    boolean maxRatingViolated = game.getRatingMax() != null && playerRating > game.getRatingMax();

    if (!ignoreRating && (minRatingViolated || maxRatingViolated)) {
      showRatingOutOfBoundsConfirmation(playerRating, game, password);
      return;
    }

    if (game.isPasswordProtected() && password == null) {
      showEnterPasswordDialog(game, ignoreRating);
      return;
    }

    log.info("Joining game: '{}' ({})", game.getTitle(), game.getId());

    Set<String> simModUIds = game.getSimMods().keySet();
    // The replaced launch is over, and the server told, before this game is asked for.
    customGameFuture = endPendingLaunch("another game is being joined").thenCompose(_ -> {
      requireLatestCustomRequest(request);
      return prepareAndLaunchGameWhenReady(game.getFeaturedMod(), simModUIds, game.getMapFolderName(), () -> {
        requireLatestCustomRequest(request);
        return fafServerAccessor.requestJoinGame(game.getId(), password).orTimeout(2, TimeUnit.MINUTES);
      });
    }).exceptionally(
        throwable -> {
          switch (ConcurrentUtil.unwrapIfCompletionException(throwable)) {
            case GameJoinFailedException e ->
                log.warn("Game with id '{}' could not be joined. Reason: {}", e.getGameId(), e.getFailureReason(), e);
            case CancellationException e -> log.info("Joining Game with id '{}' cancelled", game.getId());
            case GameAlreadyStartingException e ->
                log.info("Game with id '{}' not joined: {}", game.getId(), e.getMessage());
            case null, default -> {
              log.error("Game could not be joined", throwable);
              notificationService.addImmediateErrorNotification(throwable, "games.couldNotJoin");
            }
          }
          return null;
        });
  }

  /** Takes the game slot for a tutorial or offline game, so it can't overlap an online launch; null when taken. */
  private PendingLaunch claimOfflineSlot() {
    PendingLaunch pending = new PendingLaunch(false, false, new CompletableFuture<>());
    pending.networksStarted.complete(null);
    // A host or join request still preparing its own game files keeps them.
    if (customRequestInFlight() || !pendingLaunch.compareAndSet(null, pending)) {
      log.info("A game is being started or played, ignoring offline game launch");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return null;
    }
    return pending;
  }

  private void releaseSlot(PendingLaunch pending) {
    pending.workSettled.complete(null);
    pendingLaunch.compareAndSet(pending, null);
    pending.finished.complete(null);
  }

  /**
   * Brings a featured mod's game files up to date once every earlier update has settled; every update of the shared
   * game files goes through here.
   */
  public CompletableFuture<Void> updateGameFiles(String featuredModName) {
    synchronized (fileUpdateLock) {
      CompletableFuture<Void> update = lastFileUpdate.handle((_, _) -> null).thenCompose(
          _ -> featuredModService.updateFeaturedModToLatest(featuredModName, false));
      lastFileUpdate = update;
      return update;
    }
  }

  /** Settles once every game file update started so far has settled. */
  private CompletableFuture<Void> gameFileUpdatesSettled() {
    synchronized (fileUpdateLock) {
      return lastFileUpdate.handle((_, _) -> null);
    }
  }

  private boolean customRequestInFlight() {
    CompletableFuture<Void> request = customGameFuture;
    return request != null && !request.isDone();
  }

  /** Fails a host or join request that a newer one has replaced, before it is prepared or sent. */
  private void requireLatestCustomRequest(int request) {
    if (customRequests.get() != request) {
      throw new CancellationException("A newer host or join request replaced this one");
    }
  }

  private void requireLatestSearch(int search) {
    if (searches.get() != search) {
      throw new CancellationException("The matchmaker search was stopped");
    }
  }

  private void showEnterPasswordDialog(GameInfo game, boolean ignoreRating) {
    EnterPasswordController enterPasswordController = uiService.loadFxml("theme/enter_password.fxml");
    enterPasswordController.setPasswordEnteredListener(this::join);
    enterPasswordController.setGame(game);
    enterPasswordController.setIgnoreRating(ignoreRating);
    enterPasswordController.showPasswordDialog(StageHolder.getStage());
  }

  private void showRatingOutOfBoundsConfirmation(int playerRating, GameInfo game, String password) {
    notificationService.addNotification(new ImmediateNotification(i18n.get("game.joinGameRatingConfirmation.title"),
                                                                  i18n.get("game.joinGameRatingConfirmation.text",
                                                                           game.getRatingMin(), game.getRatingMax(),
                                                                           playerRating), Severity.INFO, List.of(
        new Action(i18n.get("game.join"), () -> join(game, password, true)), new Action(i18n.get("game.cancel")))));
  }

  public void startSearchMatchmaker() {
    if (isRunning()) {
      log.info("Game is running, ignoring matchmaking search request");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return;
    }

    if (waitingForMatchMakerGame()) {
      log.info("Matchmaker search has already been started, ignoring call");
      return;
    }

    if (!preferencesService.hasValidGamePath()) {
      gamePathHandler.chooseAndValidateGameDirectory().thenRun(this::startSearchMatchmaker);
      return;
    }

    log.info("Matchmaking search has been started");

    int search = searches.incrementAndGet();
    // Listens at once; a match that arrives after the search was stopped starts nothing.
    CompletableFuture<GameLaunchResponse> match = fafServerAccessor.startSearchMatchmaker().thenApply(response -> {
      requireLatestSearch(search);
      return response;
    });
    // The game files belong to whichever game starts. They're brought up to date now only when no other game is being
    // started or requested, and again by the matched launch once it holds the game slot, which is quick when nothing
    // changed. A match that arrives while another launch holds the slot is refused without touching the files.
    boolean filesFree = pendingLaunch.get() == null && !customRequestInFlight();
    CompletableFuture<Void> earlyUpdate = filesFree ? updateGameFiles(FAF.getTechnicalName()) : completedFuture(null);
    matchmakerFuture = earlyUpdate.thenCompose(_ -> match).thenCompose(response -> {
      requireLatestSearch(search);
      // A host or join request that is still preparing its own game files keeps them: one game at a time.
      if (customRequestInFlight()) {
        throw new GameAlreadyStartingException(response.getUid());
      }
      // Checked again once the launch holds the slot: a stop from then on finds the launch and ends it.
      return startOnlineGame(response, () -> {
        requireLatestSearch(search);
        return updateGameFiles(FAF.getTechnicalName());
      });
    });

    matchmakerFuture.whenComplete((_, throwable) -> {
      if (throwable != null) {
        throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
        if (throwable instanceof CancellationException) {
          log.info("Matchmaking search has been cancelled");
          // Only a matched game: a custom game that started meanwhile has its own way to end.
          PendingLaunch pending = pendingLaunch.get();
          if (pending != null && pending.matchmade && endLaunch(pending, "the matchmaker search was cancelled")) {
            notificationService.addNotification(
                new ServerNotification(i18n.get("matchmaker.cancelled.title"), i18n.get("matchmaker.cancelled"),
                                       Severity.INFO));
          }
        } else if (throwable instanceof GameAlreadyStartingException) {
          log.info("Matchmade game not started: {}", throwable.getMessage());
        } else {
          log.warn("Matchmade game could not be started", throwable);
        }
      } else {
        log.info("Matchmaker queue exited");
      }
    });
  }

  public void stopSearchMatchmaker() {
    log.info("Stopping matchmaker search");
    searches.incrementAndGet();
    if (matchmakerFuture != null) {
      matchmakerFuture.cancel(true);
    }
  }

  public boolean isRunning() {
    return running.get();
  }

  /** Whether a game holds the game slot: an online, tutorial or offline game being started or played. */
  public boolean isLaunching() {
    return pendingLaunch.get() != null;
  }

  private boolean waitingForMatchMakerGame() {
    return matchmakerFuture != null && !matchmakerFuture.isDone();
  }

  private Process launchOnlineGame(GameParameters gameParameters, Integer gpgPort, Integer replayPort) {
    fafServerAccessor.setPingIntervalSeconds(5);
    fafServerAccessor.setTimeoutLoginReconnectSeconds(5);
    gameKilled = false;
    return forgedAllianceLaunchService.launchOnlineGame(gameParameters, gpgPort, replayPort, iceAdapter.gameArguments());
  }

  private CompletableFuture<Integer> startIceAdapter(int uid) {
    return coturnService.getIceSession(uid)
                        .timeout(API_REQUEST_TIMEOUT)
                        .toFuture()
                        .thenCompose(session -> iceAdapter.start(uid, session.forceRelay()).thenApply(result -> {
                          iceAdapter.setIceServers(session.servers());
                          return result;
                        }));
  }

  private Mono<League> getDivisionInfo(String leaderboard) {
    return leaderboardService.getActiveLeagueEntryForPlayer(playerService.getCurrentPlayer(), leaderboard)
                             .map(LeagueEntry::subdivision)
                             .map(subdivision -> {
                               Division divisionBean = subdivision.division();
                               String division = divisionBean == null ? null : divisionBean.nameKey();
                               String subDivision = subdivision.nameKey();
                               return new League(division, subDivision);
                             })
                             .defaultIfEmpty(new League("unlisted", null))
                             .timeout(API_REQUEST_TIMEOUT)
                             .onErrorResume(TimeoutException.class, e -> {
                               log.warn("League of the current player not known in time, starting the game without it", e);
                               return Mono.just(new League("unlisted", null));
                             });
  }

  private void handleTermination(Process finishedProcess) {
    fafServerAccessor.setPingIntervalSeconds(25);
    fafServerAccessor.setTimeoutLoginReconnectSeconds(30);
    int exitCode = finishedProcess.exitValue();
    log.info("Forged Alliance terminated with exit code {}", exitCode);
    Optional<Path> logFilePath = loggingService.getMostRecentGameLogFile();
    Optional<String> logFileContent = logFilePath.map(file -> {
      try {
        final String logFileText = logMasker.maskMessage(Files.readString(file));
        Files.writeString(file, logFileText);
        return logFileText;
      } catch (IOException e) {
        log.warn("Could not open log file", e);
        return null;
      }
    });

    if (!gameKilled) {
      if (exitCode != 0) {
        alertOnBadExit(exitCode, logFilePath, logFileContent);
      } else if (notificationPrefs.isAfterGameReviewEnabled()) {
        askForGameRate();
      }
    }
  }

  private void askForGameRate() {
    GameInfo game = getRunningGame();
    if (game == null) {
      return;
    }

    notificationService.addNotification(
        new PersistentNotification(i18n.get("game.ended", game.getTitle()), Severity.INFO, List.of(
            new Action(i18n.get("game.rate"), () -> navigationHandler.navigateTo(new ShowReplayEvent(game.getId()))))));
  }

  private void alertOnBadExit(int exitCode, Optional<Path> logFilePath, Optional<String> logFileContent) {
    if (exitCode == -1073741515) {
      notificationService.addImmediateWarnNotification("game.crash.notInitialized");
    } else {
      notificationService.addNotification(new ImmediateNotification(i18n.get("errorTitle"),
                                                                    i18n.get("game.crash", exitCode,
                                                                             logFilePath.map(Path::toString)
                                                                                        .orElse("")), WARN, List.of(
          new Action(i18n.get("game.open.log"),
                     () -> platformService.reveal(logFilePath.orElse(operatingSystem.getLoggingDirectory()))),
          new DismissAction(i18n)), getAnalysisButtonIfNecessary(logFileContent).orElse(null)));
    }
  }

  private Optional<Parent> getAnalysisButtonIfNecessary(Optional<String> logFileContent) {
    return logFileContent.map(content -> {
      final Map<String, Action> analysisResult = logAnalyzerService.analyzeLogContents(content);
      if (!analysisResult.isEmpty()) {
        final StringBuilder message = new StringBuilder();
        final List<Action> actions = new ArrayList<>();
        analysisResult.forEach((msg, action) -> {
          message.append(" - ").append(msg).append(System.lineSeparator());
          if (action != null) {
            actions.add(action);
          }
        });
        actions.add(new DismissAction(i18n));

        final Region infoIcon = new Region();
        infoIcon.setId("btnInfoIcon");
        infoIcon.getStyleClass().add("icon");
        infoIcon.getStyleClass().add("icon24x24");
        infoIcon.getStyleClass().add("info-icon");
        final Button showAnalysisBtn = new Button(i18n.get("game.log.analysis.solutionBtn"), infoIcon);
        showAnalysisBtn.setDefaultButton(true);
        showAnalysisBtn.setOnAction(_ -> notificationService.addNotification(
            new ImmediateNotification(i18n.get("game.log.analysis"), message.toString(), WARN, actions)));

        return showAnalysisBtn;
      }
      return null;
    });
  }


  /** Ends the online launch and stops whatever game runs. */
  private void killGame(String reason) {
    // Read first: ending the launch runs its cleanup, which clears the running game.
    Process game = process.get();
    // The launch stops its game under the lock that starts it, also before the client knows that game as running.
    PendingLaunch pending = pendingLaunch.get();
    // An offline game that is still preparing isn't the server's to end; one whose game has started is stopped.
    boolean endable = pending != null && (pending.online || pending.hasGame());
    if (endable && (endLaunch(pending, reason) || game != null && pending.started(game))) {
      // Stopped now, or its game was stopped or has exited already.
      return;
    }
    if (game != null && game.isAlive()) {
      gameKilled = true;
      log.info("ForgedAlliance still running, destroying process");
      game.destroy();
    }
  }

  public void launchTutorial(MapVersion mapVersion, String technicalMapName) {
    if (isRunning()) {
      log.info("Game is running, ignoring tutorial launch");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return;
    }

    if (!preferencesService.hasValidGamePath()) {
      gamePathHandler.chooseAndValidateGameDirectory().thenAccept(_ -> launchTutorial(mapVersion, technicalMapName));
      return;
    }

    PendingLaunch slot = claimOfflineSlot();
    if (slot == null) {
      return;
    }
    String mapFolderName = mapVersion.folderName();
    CompletableFuture<Void> downloadMapFuture;
    CompletableFuture<Void> updateTutorialFuture;
    try {
      downloadMapFuture = mapService.downloadIfNecessary(mapFolderName).toFuture();
      updateTutorialFuture = updateGameFiles(TUTORIALS.getTechnicalName());
    } catch (RuntimeException e) {
      releaseSlot(slot);
      throw e;
    }
    // Ending the launch or a failed update doesn't wait for the map; the slot is kept until the update settles.
    updateTutorialFuture.whenComplete((_, failure) -> {
      slot.workSettled.complete(null);
      if (failure != null) {
        slot.end(failure, () -> gameKilled = true);
      }
    });
    CompletableFuture.allOf(updateTutorialFuture, downloadMapFuture).whenComplete((_, failure) -> {
      if (failure == null) {
        slot.ready.complete(null);
      } else {
        slot.ready.completeExceptionally(failure);
      }
    });

    slot.ready.thenApply(_ -> slot.startGame(
                         () -> forgedAllianceLaunchService.launchOfflineGame(technicalMapName)))
                     .whenCompleteAsync((process, _) -> {
                       if (process != null) {
                         this.process.set(process);
                       }
                     }, fxApplicationThreadExecutor)
                     .thenCompose(Process::onExit)
                     .thenAccept(this::handleTermination)
                     .whenComplete((_, _) -> releaseSlot(slot))
                     .exceptionally(throwable -> {
                       throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
                       if (throwable instanceof CancellationException) {
                         log.info("Tutorial launch ended before its game started: {}", throwable.getMessage());
                         return null;
                       }
                       log.error("Launching tutorials failed", throwable);
                       if (throwable instanceof NotifiableException notifiableException) {
                         notificationService.addErrorNotification(notifiableException);
                       } else {
                         notificationService.addImmediateErrorNotification(throwable, "tutorial.launchFailed");
                       }
                       return null;
                     });
  }

  public void startOffline() {
    if (isRunning()) {
      log.info("Game is running, ignoring start offline request");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return;
    }

    if (!preferencesService.hasValidGamePath()) {
      gamePathHandler.chooseAndValidateGameDirectory().thenAccept(_ -> startOffline());
      return;
    }

    PendingLaunch slot = claimOfflineSlot();
    if (slot == null) {
      return;
    }
    slot.workSettled.complete(null);
    // It updates no files itself, but doesn't start while another update still writes them.
    CompletableFuture<Process> launched = gameFileUpdatesSettled().thenApplyAsync(
        _ -> slot.startGame(() -> forgedAllianceLaunchService.launchOfflineGame(null)));
    launched.whenCompleteAsync((process, _) -> {
              if (process != null) {
                this.process.set(process);
              }
            }, fxApplicationThreadExecutor)
            .thenCompose(Process::onExit)
            .thenAccept(this::handleTermination)
            .whenComplete((_, _) -> releaseSlot(slot))
            .exceptionally(throwable -> {
              throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
              if (throwable instanceof CancellationException) {
                log.info("Offline game launch ended before its game started: {}", throwable.getMessage());
                return null;
              }
              log.error("Launching offline game failed", throwable);
              if (throwable instanceof NotifiableException notifiableException) {
                notificationService.addErrorNotification(notifiableException);
              } else {
                notificationService.addImmediateErrorNotification(throwable, "tutorial.launchFailed");
              }
              return null;
            });
  }

  public Long getRunningProcessId() {
    return this.pid.getValue();
  }

  public GameInfo getRunningGame() {
    return runningGame.getValue();
  }

  public ReadOnlyObjectProperty<GameInfo> runningGameProperty() {
    return runningGame.getReadOnlyProperty();
  }
}
