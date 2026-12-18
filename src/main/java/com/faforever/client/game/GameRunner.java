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
import java.util.concurrent.atomic.AtomicBoolean;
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
  private CompletableFuture<Void> customGameFuture;
  private boolean gameKilled;
  // Set from a launch response until that game is over. Launch requests aren't exclusive while they wait for the
  // server: two host or join requests get the same response, and a matchmaker match or a late answer to an earlier
  // request can arrive while another game is starting or running. The game and its network start once: a second start
  // would replace the first game's network choice and close its connection.
  private final AtomicBoolean launching = new AtomicBoolean();
  // The launch whose game process doesn't exist yet, so that it can be ended before the next one starts.
  private volatile PendingLaunch pendingLaunch;

  /**
   * What a launch waits for before it starts the game, the start of its networks within that, and the end of the whole
   * launch, its cleanup included.
   */
  private record PendingLaunch(CompletableFuture<Void> ready, CompletableFuture<Void> networksStarted,
                               CompletableFuture<Void> finished) {

    /** Fails the launch once both network starts have settled, so a later launch can't overlap them. */
    void endOnceNetworksSettle(Throwable failure) {
      networksStarted.whenComplete((_, _) -> ready.completeExceptionally(failure));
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
                       killGame();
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
    if (!launching.compareAndSet(false, true)) {
      GameAlreadyStartingException refused = new GameAlreadyStartingException(gameLaunchResponse.getUid());
      log.info(refused.getMessage());
      return CompletableFuture.failedFuture(refused);
    }
    CompletableFuture<Void> finished = new CompletableFuture<>();
    CompletableFuture<Void> game;
    try {
      game = launchGame(gameLaunchResponse, finished);
    } catch (RuntimeException e) {
      launching.set(false);
      finished.complete(null);
      throw e;
    }
    return game.whenComplete((_, _) -> {
      launching.set(false);
      finished.complete(null);
    });
  }

  private CompletableFuture<Void> launchGame(GameLaunchResponse gameLaunchResponse, CompletableFuture<Void> finished) {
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
    CompletableFuture<Integer> runIceAdapterFuture = taskService.submitFutureTask("iceAdapter.connecting",
                                                                                  () -> startIceAdapter(uid));

    CompletableFuture<Void> networksStarted = CompletableFuture.allOf(runReplayServerFuture, runIceAdapterFuture);
    CompletableFuture<Void> ready = new CompletableFuture<>();
    CompletableFuture.allOf(downloadMapFuture, loadLeagueInfoFuture, networksStarted).whenComplete((_, failure) -> {
      if (failure == null) {
        ready.complete(null);
      } else {
        ready.completeExceptionally(failure);
      }
    });
    PendingLaunch pending = new PendingLaunch(ready, networksStarted, finished);
    // A failed network start ends the launch without waiting for the map download.
    networksStarted.whenComplete((_, failure) -> {
      if (failure != null) {
        pending.endOnceNetworksSettle(failure);
      }
    });
    pendingLaunch = pending;

    return ready.whenComplete((_, _) -> {
                  if (pendingLaunch == pending) {
                    pendingLaunch = null;
                  }
                })
                .thenApply(_ -> gameMapper.map(gameLaunchResponse, loadLeagueInfoFuture.join()))
                .thenApply(parameters -> launchOnlineGame(parameters, runIceAdapterFuture.join(),
                                                          runReplayServerFuture.join()))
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
   * Ends a launch that hasn't started its game yet, when another game replaces it or the server ends it. Completes when
   * that launch is over, its cleanup included.
   */
  private CompletableFuture<Void> endPendingLaunch(String reason) {
    PendingLaunch pending = pendingLaunch;
    if (pending == null) {
      return completedFuture(null);
    }
    log.info("Ending the game launch that hasn't started its game: {}", reason);
    pending.endOnceNetworksSettle(new CancellationException(reason));
    return pending.finished();
  }

  @VisibleForTesting
  CompletableFuture<Void> prepareAndLaunchGameWhenReady(String featuredModName, Set<String> simModUids,
                                                        @Nullable String mapFolderName,
                                                        Supplier<CompletableFuture<GameLaunchResponse>> gameLaunchSupplier) {
    CompletableFuture<Void> updateFeaturedModFuture = featuredModService.updateFeaturedModToLatest(featuredModName,
                                                                                                   false);

    CompletableFuture<Void> installSimModsFuture = simModUids.isEmpty() ? completedFuture(
        null) : modService.downloadAndEnableMods(simModUids).toFuture();
    CompletableFuture<Void> downloadMapFuture = mapFolderName == null || mapFolderName.isBlank() ? completedFuture(
        null) : mapService.downloadIfNecessary(mapFolderName).toFuture();
    return CompletableFuture.allOf(updateFeaturedModFuture, installSimModsFuture, downloadMapFuture)
                            .thenCompose(_ -> gameLaunchSupplier.get())
                            .thenCompose(this::startOnlineGame);
  }

  public void host(NewGameInfo newGameInfo) {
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
    customGameFuture = endPendingLaunch("another game is being hosted").thenCompose(
        _ -> prepareAndLaunchGameWhenReady(newGameInfo.featuredModName(), newGameInfo.simMods(), newGameInfo.map(),
                                           () -> fafServerAccessor.requestHostGame(newGameInfo)
                                                                  .orTimeout(2, TimeUnit.MINUTES))).exceptionally(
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
    customGameFuture = endPendingLaunch("another game is being joined").thenCompose(
        _ -> prepareAndLaunchGameWhenReady(game.getFeaturedMod(), simModUIds, game.getMapFolderName(),
                                           () -> fafServerAccessor.requestJoinGame(game.getId(), password)
                                                                  .orTimeout(2, TimeUnit.MINUTES))).exceptionally(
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

    if (launching.get()) {
      log.info("A game is being started, ignoring matchmaking search request");
      notificationService.addImmediateWarnNotification("game.gameRunning");
      return;
    }

    if (!preferencesService.hasValidGamePath()) {
      gamePathHandler.chooseAndValidateGameDirectory().thenRun(this::startSearchMatchmaker);
      return;
    }

    log.info("Matchmaking search has been started");

    matchmakerFuture = prepareAndLaunchGameWhenReady(FAF.getTechnicalName(), Set.of(), null,
                                                     fafServerAccessor::startSearchMatchmaker);

    matchmakerFuture.whenComplete((_, throwable) -> {
      if (throwable != null) {
        throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
        if (throwable instanceof CancellationException) {
          log.info("Matchmaking search has been cancelled");
          if (isRunning()) {
            notificationService.addNotification(
                new ServerNotification(i18n.get("matchmaker.cancelled.title"), i18n.get("matchmaker.cancelled"),
                                       Severity.INFO));
            killGame();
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
    if (matchmakerFuture != null) {
      matchmakerFuture.cancel(true);
    }
  }

  public boolean isRunning() {
    return running.get();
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


  private void killGame() {
    if (isRunning()) {
      gameKilled = true;
      log.info("ForgedAlliance still running, destroying process");
      process.get().destroy();
    } else {
      endPendingLaunch("the game was ended before it started");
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

    String mapFolderName = mapVersion.folderName();
    CompletableFuture<Void> downloadMapFuture = mapService.downloadIfNecessary(mapFolderName).toFuture();
    CompletableFuture<Void> updateTutorialFuture = featuredModService.updateFeaturedModToLatest(
        TUTORIALS.getTechnicalName(), false);

    CompletableFuture.allOf(updateTutorialFuture, downloadMapFuture)
                     .thenApply(_ -> forgedAllianceLaunchService.launchOfflineGame(technicalMapName))
                     .whenCompleteAsync((process, _) -> {
                       if (process != null) {
                         this.process.set(process);
                       }
                     }, fxApplicationThreadExecutor)
                     .thenCompose(Process::onExit)
                     .thenAccept(this::handleTermination)
                     .exceptionally(throwable -> {
                       throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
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

    CompletableFuture.supplyAsync(() -> forgedAllianceLaunchService.launchOfflineGame(null))
                     .whenCompleteAsync((process, _) -> {
                       if (process != null) {
                         this.process.set(process);
                       }
                     }, fxApplicationThreadExecutor)
                     .thenCompose(Process::onExit)
                     .thenAccept(this::handleTermination)
                     .exceptionally(throwable -> {
                       throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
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
