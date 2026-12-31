package com.faforever.client.game;

import com.faforever.client.domain.server.GameInfo;
import com.faforever.client.fx.ImageViewHelper;
import com.faforever.client.fx.JavaFxUtil;
import com.faforever.client.fx.NodeController;
import com.faforever.client.i18n.I18n;
import com.faforever.client.map.MapService;
import com.faforever.client.map.MapService.PreviewSize;
import com.faforever.client.util.TimeService;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/** The match the game crashed in, shown over the games as long as the player can return to it. */
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@RequiredArgsConstructor
public class WaitingMatchController extends NodeController<Node> {

  private final GameRunner gameRunner;
  private final MapService mapService;
  private final ImageViewHelper imageViewHelper;
  private final TimeService timeService;
  private final I18n i18n;

  private final Timeline timeLeftTimeline = new Timeline(
      new KeyFrame(javafx.util.Duration.seconds(1), _ -> updateTimeLeft()));

  public Node waitingMatchRoot;
  public Label timeLeftLabel;
  public ImageView mapImageView;
  public Label gameTitleLabel;
  public Label gameMapLabel;
  public Label numberOfPlayersLabel;
  public Button returnButton;
  public Button giveUpButton;

  @Override
  protected void onInitialize() {
    JavaFxUtil.bindManagedToVisible(waitingMatchRoot);
    waitingMatchRoot.visibleProperty().bind(gameRunner.matchWaitingProperty());

    timeLeftTimeline.setCycleCount(Timeline.INDEFINITE);

    var game = gameRunner.runningGameProperty();
    gameTitleLabel.textProperty()
                  .bind(game.flatMap(GameInfo::titleProperty).map(StringUtils::normalizeSpace).when(showing));
    gameMapLabel.textProperty().bind(game.flatMap(GameInfo::mapFolderNameProperty).when(showing));
    mapImageView.imageProperty()
                .bind(game.flatMap(GameInfo::mapFolderNameProperty)
                          .map(mapFolderName -> mapService.loadPreview(mapFolderName, PreviewSize.SMALL))
                          .flatMap(imageViewHelper::createPlaceholderImageOnErrorObservable)
                          .when(showing));
    numberOfPlayersLabel.textProperty()
                        .bind(game.flatMap(gameValue -> Bindings.createStringBinding(
                            () -> i18n.get("game.detail.players.format", gameValue.getNumActivePlayers(),
                                           gameValue.getMaxPlayers()), gameValue.numActivePlayersProperty(),
                            gameValue.maxPlayersProperty())).when(showing));
  }

  @Override
  public void onShow() {
    updateTimeLeft();
    timeLeftTimeline.playFromStart();
  }

  @Override
  public void onHide() {
    timeLeftTimeline.stop();
  }

  private void updateTimeLeft() {
    Instant waitsUntil = gameRunner.matchWaitsUntilProperty().get();
    if (waitsUntil == null) {
      timeLeftLabel.setText("");
    } else {
      Duration timeLeft = Duration.between(Instant.now(), waitsUntil);
      timeLeftLabel.setText(
          i18n.get("game.return.timeLeft", timeService.shortDuration(timeLeft.isNegative() ? Duration.ZERO : timeLeft)));
    }
  }

  public void onReturnButtonClicked() {
    gameRunner.returnToMatch();
  }

  public void onGiveUpButtonClicked() {
    gameRunner.giveUpMatch();
  }

  @Override
  public Node getRoot() {
    return waitingMatchRoot;
  }
}
