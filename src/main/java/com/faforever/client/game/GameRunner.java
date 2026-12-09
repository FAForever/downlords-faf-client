package com.faforever.client.game;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.domain.api.Division;
import com.faforever.client.domain.api.LeagueEntry;
import com.faforever.client.domain.api.MapVersion;
import com.faforever.client.domain.server.GameInfo;
import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.exception.NotifiableException;
import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.api.TokenRetriever;
import com.faforever.client.fa.RebuiltEngineExecutable;
import com.faforever.client.fa.RebuiltEngineHandoff;
import com.faforever.client.fa.RebuiltEngineRelease;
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
import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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

  private final FafServerAccessor fafServerAccessor;
  private final ForgedAllianceLaunchService forgedAllianceLaunchService;
  private final RebuiltEngineRelease rebuiltEngineRelease;
  private final TokenRetriever tokenRetriever;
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
  // request can arrive while another game is starting or running. The game and its network adapter start once: a
  // second start would replace the first game's network choice and close its connection.
  private final AtomicBoolean launching = new AtomicBoolean();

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
    CompletableFuture<Void> game;
    try {
      game = launchGame(gameLaunchResponse);
    } catch (RuntimeException e) {
      // No chain runs to stop the adapter; the next game can only prepare one after this one's is stopped.
      try {
        iceAdapter.stop();
      } catch (RuntimeException stopFailure) {
        e.addSuppressed(stopFailure);
      } finally {
        launching.set(false);
      }
      throw e;
    }
    return game.whenComplete((_, _) -> launching.set(false));
  }

  private CompletableFuture<Void> launchGame(GameLaunchResponse gameLaunchResponse) {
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

    return CompletableFuture.allOf(downloadMapFuture, loadLeagueInfoFuture, runReplayServerFuture, runIceAdapterFuture)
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

  @VisibleForTesting
  CompletableFuture<Void> prepareAndLaunchGameWhenReady(String featuredModName, Set<String> simModUids,
                                                        @Nullable String mapFolderName,
                                                        Supplier<CompletableFuture<GameLaunchResponse>> gameLaunchSupplier) {
    return prepareAndLaunchGameWhenReady(featuredModName, simModUids, mapFolderName, gameLaunchSupplier, null);
  }

  /**
   * The game's files first (featured mod, sim mods, map), then the game. The original exe: the server is asked for the
   * game ({@code gameLaunchSupplier}) and the client starts it with the ICE adapter. The rebuilt engine has no GPGNet:
   * it is handed {@code handoffIntent} and asks the server itself ({@link #handOver}).
   */
  @VisibleForTesting
  CompletableFuture<Void> prepareAndLaunchGameWhenReady(String featuredModName, Set<String> simModUids,
                                                        @Nullable String mapFolderName,
                                                        Supplier<CompletableFuture<GameLaunchResponse>> gameLaunchSupplier,
                                                        @Nullable Map<String, Object> handoffIntent) {
    // A rebuilt engine exe that isn't a release the client can start would refuse the game: say so before anything
    // else happens (hosting, joining or the matchmaker queue).
    Path executable = forgedAllianceLaunchService.getExecutablePath();
    boolean rebuiltEngine = executable != null && RebuiltEngineExecutable.isRebuiltEngine(executable);
    if (rebuiltEngine) {
      try {
        rebuiltEngineRelease.check(executable);
      } catch (RebuiltEngineRelease.NotOfficialException e) {
        return CompletableFuture.failedFuture(e);
      }
      if (handoffIntent == null) {
        return CompletableFuture.failedFuture(new IllegalStateException("the rebuilt engine needs a handoff"));
      }
    }
    CompletableFuture<Void> updateFeaturedModFuture = featuredModService.updateFeaturedModToLatest(featuredModName,
                                                                                                   false);

    CompletableFuture<Void> installSimModsFuture = simModUids.isEmpty() ? completedFuture(
        null) : modService.downloadAndEnableMods(simModUids).toFuture();
    CompletableFuture<Void> downloadMapFuture = mapFolderName == null || mapFolderName.isBlank() ? completedFuture(
        null) : mapService.downloadIfNecessary(mapFolderName).toFuture();
    CompletableFuture<Void> ready = CompletableFuture.allOf(updateFeaturedModFuture, installSimModsFuture,
                                                            downloadMapFuture);
    if (rebuiltEngine) {
      return ready.thenCompose(_ -> handOver(featuredModName, handoffIntent));
    }
    return ready.thenCompose(_ -> gameLaunchSupplier.get()).thenCompose(this::startOnlineGame);
  }

  /**
   * The rebuilt engine plays the game itself: the client signs out of the lobby server (it keeps one connection per
   * account, and the game signs in as this player), starts the exe with the handoff, gives it the access token and
   * {@code intent}, and signs in again once the game has quit.
   */
  private CompletableFuture<Void> handOver(String featuredModName, Map<String, Object> intent) {
    if (!launching.compareAndSet(false, true)) {
      GameAlreadyStartingException refused = new GameAlreadyStartingException(0);
      log.info(refused.getMessage());
      return CompletableFuture.failedFuture(refused);
    }
    Map<String, Object> handed = new LinkedHashMap<>(intent);
    handed.put("files", featuredModName); // the client's init.lua doesn't name the featured mod it readied
    RebuiltEngineHandoff handoff;
    try {
      handoff = new RebuiltEngineHandoff(handed,
                                         () -> tokenRetriever.getRefreshedTokenValue().block(Duration.ofSeconds(30)),
                                         this::onHandedOverState);
    } catch (IOException e) {
      launching.set(false);
      return CompletableFuture.failedFuture(e);
    }
    fafServerAccessor.disconnect();
    Process started;
    try {
      started = forgedAllianceLaunchService.launchHandedOverGame(handoff.gameArguments());
    } catch (RuntimeException e) {
      handoff.close();
      signInAgain();
      launching.set(false);
      return CompletableFuture.failedFuture(e);
    }
    return CompletableFuture.completedFuture(started)
                            .whenCompleteAsync((game, _) -> this.process.set(game), fxApplicationThreadExecutor)
                            .thenCompose(Process::onExit)
                            .thenAccept(this::handleTermination)
                            .whenComplete((_, _) -> {
                              handoff.close();
                              signInAgain();
                            })
                            .whenCompleteAsync((_, _) -> {
                              process.set(null);
                              launching.set(false);
                            }, fxApplicationThreadExecutor);
  }

  private void signInAgain() {
    fafServerAccessor.connectAndLogIn()
                     .subscribe(_ -> log.info("Signed in to the lobby server again after the rebuilt engine's game"),
                                throwable -> log.warn("Could not sign in to the lobby server again", throwable));
  }

  /** What the rebuilt engine's game reports; a failure is shown, the rest goes to the log. */
  private void onHandedOverState(String state, String detail) {
    if ("failed".equals(state)) {
      notificationService.addImmediateWarnNotification("game.rebuiltEngine.failed", detail);
    }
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

    customGameFuture = prepareAndLaunchGameWhenReady(newGameInfo.featuredModName(), newGameInfo.simMods(),
                                                     newGameInfo.map(),
                                                     () -> fafServerAccessor.requestHostGame(newGameInfo)
                                                                            .orTimeout(2, TimeUnit.MINUTES),
                                                     hostIntent(newGameInfo)).exceptionally(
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

  private static Map<String, Object> hostIntent(NewGameInfo game) {
    String visibility = game.gameVisibility() == null ? null : game.gameVisibility().name().toLowerCase();
    return RebuiltEngineHandoff.host(game.title(), game.map(), game.featuredModName(), game.password(), visibility,
                                     game.ratingMin(), game.ratingMax(), game.enforceRatingRange());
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
    customGameFuture = prepareAndLaunchGameWhenReady(game.getFeaturedMod(), simModUIds, game.getMapFolderName(),
                                                     () -> fafServerAccessor.requestJoinGame(game.getId(), password)
                                                                            .orTimeout(2, TimeUnit.MINUTES),
                                                     RebuiltEngineHandoff.join(game.getId(), password)).exceptionally(
        throwable -> {
          switch (ConcurrentUtil.unwrapIfCompletionException(throwable)) {
            case GameJoinFailedException e ->
                log.warn("Game with id '{}' could not be joined. Reason: {}", e.getGameId(), e.getFailureReason(), e);
            case CancellationException e -> log.info("Joining Game with id '{}' cancelled", game.getId());
            case GameAlreadyStartingException e ->
                log.info("Game with id '{}' not joined: {}", game.getId(), e.getMessage());
            case NotifiableException notifiableException -> {
              log.warn("Game with id '{}' could not be joined", game.getId(), notifiableException);
              notificationService.addErrorNotification(notifiableException);
            }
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
    startSearchMatchmaker(List.of(), 1);
  }

  /**
   * @param queues    the queues the player searches in; the rebuilt engine is handed them and searches itself
   * @param partySize the player's party, themselves included; the rebuilt engine searches alone only
   */
  public void startSearchMatchmaker(List<String> queues, int partySize) {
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

    Path executable = forgedAllianceLaunchService.getExecutablePath();
    if (executable != null && RebuiltEngineExecutable.isRebuiltEngine(executable) && partySize > 1) {
      log.info("The rebuilt engine searches alone only; not searching with a party of {}", partySize);
      notificationService.addImmediateWarnNotification("teammatchmaking.rebuiltEngine.party");
      return;
    }
    matchmakerFuture = prepareAndLaunchGameWhenReady(FAF.getTechnicalName(), Set.of(), null,
                                                     fafServerAccessor::startSearchMatchmaker,
                                                     queues.isEmpty() ? null : RebuiltEngineHandoff.queue(queues));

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
        } else if (throwable instanceof NotifiableException notifiableException) {
          log.warn("Matchmade game could not be started", notifiableException);
          notificationService.addErrorNotification(notifiableException);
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
    return forgedAllianceLaunchService.launchOnlineGame(gameParameters, gpgPort, replayPort);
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
