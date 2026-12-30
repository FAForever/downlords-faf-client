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
import com.faforever.client.util.TimeService;
import com.faforever.commons.lobby.GameJoinFailedException;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameStatus;
import com.faforever.commons.lobby.NoticeInfo;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.util.concurrent.Uninterruptibles;
import jakarta.annotation.Nullable;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ObservableValue;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.layout.Region;
import javafx.util.Subscription;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

  /** How the wait for a player whose game crashed in a running match ends. */
  private enum SeatDecision {RETURN, GIVE_UP, MATCH_OVER, TOO_LATE}

  /** What starts an online game, also when it goes on in its match after a crash. */
  private record OnlineGame(GameParameters parameters, int gpgPort, int replayPort, PlayerInfo player) {}

  /**
   * The seat in a match without a time limit of its own. The other players' games wait for a lost player for less, and
   * the server holds the match's results back while a player is still in it.
   */
  private static final Duration SEAT_HELD_WITHOUT_LIMIT = Duration.ofMinutes(5);
  private static final Duration SEND_TIME = Duration.ofMillis(250);
  /** What the server says, in a plain notice, when it can't restore the session of a match. */
  private static final List<String> SESSION_GONE = List.of("The game you were connected to no longer exists",
                                                           "The game you were connected to is no longer available",
                                                           "You are not part of this game");
  /** What the game writes to its log once it plays in its match again, or when it can't. */
  private static final String RETURNED_LOG_LINE = "REJOIN: caught up";
  private static final Pattern RETURN_REFUSED_PATTERN = Pattern.compile("REJOIN: refused: (.+)");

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
  private final DesyncReportService desyncReportService;
  private final TimeService timeService;

  private final MaskPatternLayout logMasker = new MaskPatternLayout();
  private final SimpleObjectProperty<Integer> runningGameId = new SimpleObjectProperty<>();
  private final ObjectProperty<Process> process = new SimpleObjectProperty<>();

  private final ReadOnlyObjectWrapper<GameInfo> runningGame = new ReadOnlyObjectWrapper<>();
  private final ReadOnlyBooleanWrapper running = new ReadOnlyBooleanWrapper();
  private final ReadOnlyObjectWrapper<Long> pid = new ReadOnlyObjectWrapper<>();
  /** Whether the game crashed in a match that goes on, and the player hasn't returned or given up yet. */
  private final ReadOnlyBooleanWrapper matchWaiting = new ReadOnlyBooleanWrapper();
  /** Until when the player can return to that match. */
  private final ReadOnlyObjectWrapper<Instant> matchWaitsUntil = new ReadOnlyObjectWrapper<>();

  private CompletableFuture<Void> matchmakerFuture;
  private CompletableFuture<Void> customGameFuture;
  private volatile boolean gameKilled;
  private volatile CompletableFuture<SeatDecision> seatDecision = completedFuture(SeatDecision.GIVE_UP);
  private volatile ImmediateNotification returnQuestion;

  @Override
  public void afterPropertiesSet() {
    runningGame.bind(runningGameId.flatMap(gameService::observeByUid));

    ObservableValue<Boolean> processAlive = process.flatMap(process -> {
      BooleanProperty isAlive = new SimpleBooleanProperty(process.isAlive());
      process.onExit().thenRunAsync(() -> isAlive.set(false), fxApplicationThreadExecutor);
      return isAlive;
    });
    // A player whose match waits is still in that game, for the server as well.
    running.bind(Bindings.createBooleanBinding(
        () -> matchWaiting.get() || Boolean.TRUE.equals(processAlive.getValue()), processAlive, matchWaiting));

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


    // The seat belongs to the player who crashed: nobody returns to it signed out or with another account
    playerService.currentPlayerProperty().subscribe((oldPlayer, newPlayer) -> {
      if (matchWaiting.get() && !Objects.equals(oldPlayer, newPlayer)) {
        giveUpMatch();
      }
    });

    fafServerAccessor.connectionStateProperty().subscribe((oldState, newState) -> {
      if (isRunning() && newState == ConnectionState.CONNECTED && oldState != ConnectionState.CONNECTED) {
        fafServerAccessor.restoreGameSession(runningGameId.get());
      }
    });
  }

  public ReadOnlyBooleanProperty runningProperty() {
    return running.getReadOnlyProperty();
  }

  public ReadOnlyBooleanProperty matchWaitingProperty() {
    return matchWaiting.getReadOnlyProperty();
  }

  public ReadOnlyObjectProperty<Instant> matchWaitsUntilProperty() {
    return matchWaitsUntil.getReadOnlyProperty();
  }

  /** Starts the crashed game again, to go on in the match that waits. */
  public void returnToMatch() {
    seatDecision.complete(SeatDecision.RETURN);
  }

  /** Leaves the match that waits, as if the player had quit the game. */
  public void giveUpMatch() {
    seatDecision.complete(SeatDecision.GIVE_UP);
  }

  /** The server hears that the player left before the connection to it closes with the other services. */
  @EventListener(ContextClosedEvent.class)
  public void onClientClosing() {
    if (seatDecision.complete(SeatDecision.GIVE_UP)) {
      // Nothing says when the message has left, and what hasn't left when the connection closes is lost
      Uninterruptibles.sleepUninterruptibly(SEND_TIME);
    }
  }

  @VisibleForTesting
  CompletableFuture<Void> startOnlineGame(GameLaunchResponse gameLaunchResponse) {
    int uid = gameLaunchResponse.getUid();
    PlayerInfo player = playerService.getCurrentPlayer();
    Integer playerId = player == null ? null : player.getId();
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

    return CompletableFuture.allOf(downloadMapFuture, loadLeagueInfoFuture, runReplayServerFuture, runIceAdapterFuture)
                            .thenApply(_ -> new OnlineGame(
                                gameMapper.map(gameLaunchResponse, loadLeagueInfoFuture.join()),
                                runIceAdapterFuture.join(), runReplayServerFuture.join(), player))
                            .thenCompose(game -> playOnlineGame(launchOnlineGame(game), game, false))
                            .thenRun(() -> offerDesyncReport(uid, playerId))
                            .whenComplete((_, _) -> {
                              iceAdapter.stop();
                              replayServer.stop();
                              fafServerAccessor.notifyGameEnded();
                            })
                            .whenCompleteAsync((_, _) -> {
                              process.set(null);
                              runningGameId.set(null);
                              matchWaiting.set(false);
                            }, fxApplicationThreadExecutor);
  }

  /** Completes once the player has left the game for good: a game that crashed in a running match can be returned to. */
  private CompletableFuture<Void> playOnlineGame(Process process, OnlineGame game, boolean returned) {
    return CompletableFuture.runAsync(() -> {
                              this.process.set(process);
                              runningGameId.set(game.parameters().uid());
                              matchWaiting.set(false);
                              if (gameKilled) {
                                process.destroy();
                              }
                            }, fxApplicationThreadExecutor)
                            .thenCompose(_ -> process.onExit())
                            .thenCompose(finishedProcess -> {
                              // A return that failed ends the game normally, but it may work the next time
                              Optional<String> retryReason = iceAdapter.returnRetryReason();
                              boolean cutOff = finishedProcess.exitValue() != 0 || retryReason.isPresent();
                              if (gameKilled || !cutOff || !isPlayerOf(game) || !iceAdapter.canReturn()) {
                                handleTermination(finishedProcess, returned);
                                return completedFuture(null);
                              }
                              return holdSeat(game, finishedProcess, iceAdapter.returnTimeLeft(), retryReason).thenCompose(
                                  decision -> decision == SeatDecision.RETURN ? resumeOnlineGame(game)
                                                                              : completedFuture(null));
                            });
  }

  /** False once that player has signed out, also if another one signed in. */
  private boolean isPlayerOf(OnlineGame game) {
    return Objects.equals(game.player(), playerService.getCurrentPlayer());
  }

  private CompletableFuture<Void> resumeOnlineGame(OnlineGame game) {
    return CompletableFuture.supplyAsync(() -> relaunchOnlineGame(game))
                            .thenCompose(process -> process == null ? completedFuture(null)
                                                                    : playOnlineGame(process, game, true));
  }

  /**
   * Keeps the player's seat in the match the game crashed in, and asks whether to return, or to try again after a
   * return that failed. Nothing tells the server that the player left until the seat is given up, the match is over or
   * it no longer waits.
   */
  private CompletableFuture<SeatDecision> holdSeat(OnlineGame game, Process crashedProcess,
                                                   Optional<Duration> timeLeft, Optional<String> retryReason) {
    CompletableFuture<SeatDecision> decision = new CompletableFuture<>();
    seatDecision = decision;
    Duration seatHeld = timeLeft.orElse(SEAT_HELD_WITHOUT_LIMIT);
    Instant waitsUntil = Instant.now().plus(seatHeld);
    fxApplicationThreadExecutor.execute(() -> {
      matchWaitsUntil.set(waitsUntil);
      matchWaiting.set(true);
      // Signing out gives up only a match that already waits
      if (!isPlayerOf(game)) {
        decision.complete(SeatDecision.GIVE_UP);
      }
    });
    if (gameKilled) {
      decision.complete(SeatDecision.GIVE_UP);
    }

    Optional<String> logFileContent = finishGameLog(crashedProcess, loggingService.getMostRecentGameLogFile());
    fxApplicationThreadExecutor.execute(() -> {
      GameInfo match = getRunningGame();
      Subscription matchEnd = watchMatchEnd(game.player(), decision);
      if (!decision.isDone()) {
        String title = i18n.get(retryReason.isPresent() ? "game.return.failedTitle" : "game.return.title");
        String message = i18n.get("game.return.message", timeService.asShortTime(waitsUntil));
        returnQuestion = new ImmediateNotification(title,
                                                   retryReason.map(reason -> reason + "\n\n" + message).orElse(message),
                                                   WARN,
                                                   List.of(new Action(i18n.get("game.return.return"),
                                                                      this::returnToMatch),
                                                           new Action(i18n.get("game.return.notNow")),
                                                           new Action(i18n.get("game.return.giveUp"),
                                                                      this::giveUpMatch)),
                                                   getAnalysisButtonIfNecessary(logFileContent).orElse(null));
        notificationService.addNotification(returnQuestion);
      }
      decision.whenCompleteAsync((result, _) -> {
        matchEnd.unsubscribe();
        if (returnQuestion != null) {
          notificationService.removeNotification(returnQuestion);
          returnQuestion = null;
        }
        if (result == SeatDecision.MATCH_OVER) {
          notifySeatLost("game.return.matchOver", match);
        } else if (result == SeatDecision.TOO_LATE) {
          notifySeatLost("game.return.tooLate", match);
        }
      }, fxApplicationThreadExecutor);
    });

    return decision.completeOnTimeout(SeatDecision.TOO_LATE, seatHeld.toMillis(), TimeUnit.MILLISECONDS);
  }

  /**
   * The match is over when the server closes it or when no other player is left in it. Its game object is a new one
   * after the connection to the server was lost for a while. If it ended meanwhile there is none, and the server says
   * so when the reconnected client asks for its session. A match that is only missing may still run: the server lists
   * no match that is for friends or for other ratings.
   */
  private Subscription watchMatchEnd(PlayerInfo player, CompletableFuture<SeatDecision> decision) {
    Set<Integer> onlyThisPlayer = player == null ? null : Set.of(player.getId());
    return Subscription.combine(runningGame.flatMap(GameInfo::statusProperty).subscribe(status -> {
      if (status == GameStatus.CLOSED) {
        decision.complete(SeatDecision.MATCH_OVER);
      }
    }), runningGame.flatMap(GameInfo::allPlayersInGameProperty).subscribe(players -> {
      if (players != null && players.equals(onlyThisPlayer)) {
        decision.complete(SeatDecision.MATCH_OVER);
      }
    }), fafServerAccessor.getEvents(NoticeInfo.class)
                         .filter(notice -> notice.getText() != null && SESSION_GONE.stream()
                                                                                   .anyMatch(
                                                                                       notice.getText()::startsWith))
                         .subscribe(_ -> decision.complete(SeatDecision.MATCH_OVER))::dispose);
  }

  private void notifySeatLost(String messageKey, @Nullable GameInfo match) {
    notificationService.addNotification(
        new PersistentNotification(i18n.get(messageKey, match == null ? "" : match.getTitle()), Severity.INFO));
  }

  /** While a match waits, the player decides about it first: the server takes nobody into a second game. */
  private void warnGameRunning() {
    if (!askAboutWaitingMatch()) {
      notificationService.addImmediateWarnNotification("game.gameRunning");
    }
  }

  /** Shows the question whether to return to the match that waits again. False if no match waits. */
  public boolean askAboutWaitingMatch() {
    ImmediateNotification question = returnQuestion;
    if (question == null) {
      return false;
    }
    notificationService.removeNotification(question);
    notificationService.addNotification(question);
    return true;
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
      warnGameRunning();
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

    customGameFuture = prepareAndLaunchGameWhenReady(newGameInfo.featuredModName(), newGameInfo.simMods(),
                                                     newGameInfo.map(),
                                                     () -> fafServerAccessor.requestHostGame(newGameInfo)
                                                                            .orTimeout(2,
                                                                                       TimeUnit.MINUTES)).exceptionally(
        throwable -> {
          throwable = ConcurrentUtil.unwrapIfCompletionException(throwable);
          log.error("Game could not be hosted", throwable);
          switch (throwable) {
            case NotifiableException notifiableException ->
                notificationService.addErrorNotification(notifiableException);
            case CancellationException e -> log.info("Hosting Game cancelled");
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
      warnGameRunning();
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
    customGameFuture = prepareAndLaunchGameWhenReady(game.getFeaturedMod(), simModUIds, game.getMapFolderName(),
                                                     () -> fafServerAccessor.requestJoinGame(game.getId(), password)
                                                                            .orTimeout(2,
                                                                                       TimeUnit.MINUTES)).exceptionally(
        throwable -> {
          switch (ConcurrentUtil.unwrapIfCompletionException(throwable)) {
            case GameJoinFailedException e ->
                log.warn("Game with id '{}' could not be joined. Reason: {}", e.getGameId(), e.getFailureReason(), e);
            case CancellationException e -> log.info("Joining Game with id '{}' cancelled", game.getId());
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
      warnGameRunning();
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

  /** Null if the game wasn't started, which leaves the match. */
  private Process relaunchOnlineGame(OnlineGame game) {
    if (!isPlayerOf(game)) {
      log.info("Not returning to game {}: its player has signed out", game.parameters().uid());
      return null;
    }
    log.info("Starting the crashed game again to return to game {}", game.parameters().uid());
    fafServerAccessor.setPingIntervalSeconds(5);
    fafServerAccessor.setTimeoutLoginReconnectSeconds(5);
    try {
      return forgedAllianceLaunchService.returnToOnlineGame(game.player(), game.parameters(), game.gpgPort(),
                                                            game.replayPort(), iceAdapter.returnArguments());
    } catch (RuntimeException e) {
      log.error("The crashed game could not be started again", e);
      notificationService.addImmediateErrorNotification(e, "game.start.couldNotStart");
      return null;
    }
  }

  private Process launchOnlineGame(OnlineGame game) {
    fafServerAccessor.setPingIntervalSeconds(5);
    fafServerAccessor.setTimeoutLoginReconnectSeconds(5);
    gameKilled = false;
    return forgedAllianceLaunchService.launchOnlineGame(game.parameters(), game.gpgPort(), game.replayPort(),
                                                        iceAdapter.gameArguments());
  }

  private CompletableFuture<Integer> startIceAdapter(int uid) {
    return coturnService.getIceSession(uid)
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
                             .defaultIfEmpty(new League("unlisted", null));
  }

  private void handleTermination(Process finishedProcess) {
    handleTermination(finishedProcess, false);
  }

  private void handleTermination(Process finishedProcess, boolean returned) {
    int exitCode = finishedProcess.exitValue();
    Optional<Path> logFilePath = loggingService.getMostRecentGameLogFile();
    Optional<String> logFileContent = finishGameLog(finishedProcess, logFilePath);

    if (!gameKilled) {
      if (exitCode != 0) {
        alertOnBadExit(exitCode, logFilePath, logFileContent);
      } else if (returned && logFileContent.filter(content -> content.contains(RETURNED_LOG_LINE)).isEmpty()) {
        // A game that wasn't let back into its match ends normally too
        notifyReturnFailed(logFileContent.orElse(""));
      } else if (notificationPrefs.isAfterGameReviewEnabled()) {
        askForGameRate();
      }
    }
  }

  /** The game shows its reason only until its window closes. */
  private void notifyReturnFailed(String logFileContent) {
    GameInfo match = getRunningGame();
    String title = match == null ? "" : match.getTitle();
    Matcher refusal = RETURN_REFUSED_PATTERN.matcher(logFileContent);
    if (refusal.find()) {
      notificationService.addImmediateWarnNotification("game.return.refused", title, refusal.group(1));
    } else {
      notificationService.addImmediateWarnNotification("game.return.failed", title);
    }
  }

  private Optional<String> finishGameLog(Process finishedProcess, Optional<Path> logFilePath) {
    fafServerAccessor.setPingIntervalSeconds(25);
    fafServerAccessor.setTimeoutLoginReconnectSeconds(30);
    log.info("Forged Alliance terminated with exit code {}", finishedProcess.exitValue());
    return logFilePath.map(file -> {
      try {
        final String logFileText = logMasker.maskMessage(Files.readString(file));
        Files.writeString(file, logFileText);
        return logFileText;
      } catch (IOException e) {
        log.warn("Could not open log file", e);
        return null;
      }
    });
  }

  /** The report belongs to the account that played the game, so it is left alone if another one is signed in now. */
  private void offerDesyncReport(int uid, Integer playerId) {
    PlayerInfo player = playerService.getCurrentPlayer();
    if (playerId == null || player == null || !playerId.equals(player.getId())) {
      log.info("Desync report of game {} not offered: the account that played it is not signed in", uid);
      return;
    }
    desyncReportService.onGameEnded(uid);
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
      giveUpMatch();
    }
  }

  public void launchTutorial(MapVersion mapVersion, String technicalMapName) {
    if (isRunning()) {
      log.info("Game is running, ignoring tutorial launch");
      warnGameRunning();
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
      warnGameRunning();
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
