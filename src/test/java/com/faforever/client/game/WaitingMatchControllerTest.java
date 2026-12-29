package com.faforever.client.game;

import com.faforever.client.builders.GameInfoBuilder;
import com.faforever.client.domain.server.GameInfo;
import com.faforever.client.fx.ImageViewHelper;
import com.faforever.client.i18n.I18n;
import com.faforever.client.map.MapService;
import com.faforever.client.map.MapService.PreviewSize;
import com.faforever.client.test.PlatformTest;
import com.faforever.client.util.TimeService;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleObjectProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

public class WaitingMatchControllerTest extends PlatformTest {

  @InjectMocks
  private WaitingMatchController instance;
  @Mock
  private GameRunner gameRunner;
  @Mock
  private MapService mapService;
  @Mock
  private ImageViewHelper imageViewHelper;
  @Mock
  private TimeService timeService;
  @Mock
  private I18n i18n;

  private final ReadOnlyBooleanWrapper matchWaiting = new ReadOnlyBooleanWrapper();
  private final ReadOnlyObjectWrapper<Instant> matchWaitsUntil = new ReadOnlyObjectWrapper<>();
  private final ReadOnlyObjectWrapper<GameInfo> runningGame = new ReadOnlyObjectWrapper<>();

  @BeforeEach
  public void setUp() throws Exception {
    lenient().when(gameRunner.matchWaitingProperty()).thenReturn(matchWaiting.getReadOnlyProperty());
    lenient().when(gameRunner.matchWaitsUntilProperty()).thenReturn(matchWaitsUntil.getReadOnlyProperty());
    lenient().when(gameRunner.runningGameProperty()).thenReturn(runningGame.getReadOnlyProperty());
    lenient().when(imageViewHelper.createPlaceholderImageOnErrorObservable(any()))
             .thenAnswer(invocation -> new SimpleObjectProperty<>(invocation.getArgument(0)));
    lenient().when(i18n.get(eq("game.detail.players.format"), anyInt(), anyInt()))
             .thenAnswer(invocation -> invocation.getArgument(1) + "/" + invocation.getArgument(2));
    lenient().when(timeService.shortDuration(any()))
             .thenAnswer(invocation -> invocation.<Duration>getArgument(0).toMinutes() + " min");
    lenient().when(i18n.get(eq("game.return.timeLeft"), any())).thenAnswer(invocation -> invocation.getArgument(1));

    loadFxml("theme/play/waiting_match.fxml", _ -> instance);
  }

  @Test
  public void testShownOnlyWhileAMatchWaits() {
    assertFalse(instance.getRoot().isVisible());
    assertFalse(instance.getRoot().isManaged());

    runOnFxThreadAndWait(() -> matchWaiting.set(true));
    assertTrue(instance.getRoot().isVisible());
    assertTrue(instance.getRoot().isManaged());

    runOnFxThreadAndWait(() -> matchWaiting.set(false));
    assertFalse(instance.getRoot().isVisible());
  }

  @Test
  public void testShowsTheMatchAndWhoIsLeftInIt() {
    GameInfo game = GameInfoBuilder.create()
                                   .defaultValues()
                                   .title("all  welcome")
                                   .mapFolderName("setons.v0001")
                                   .maxPlayers(4)
                                   .teams(Map.of(2, List.of(1, 2), 3, List.of(3, 4)))
                                   .get();
    runOnFxThreadAndWait(() -> {
      matchWaiting.set(true);
      runningGame.set(game);
    });

    assertEquals("all welcome", instance.gameTitleLabel.getText());
    assertEquals("setons.v0001", instance.gameMapLabel.getText());
    assertEquals("4/4", instance.numberOfPlayersLabel.getText());
    verify(mapService).loadPreview("setons.v0001", PreviewSize.SMALL);

    runOnFxThreadAndWait(() -> game.setTeams(Map.of(2, List.of(1), 3, List.of(3, 4))));
    assertEquals("3/4", instance.numberOfPlayersLabel.getText());
  }

  @Test
  public void testShowsHowLongTheMatchWaits() {
    assertEquals("2 min", timeLeftLabelFor(Instant.now().plusSeconds(150)));
    assertEquals("0 min", timeLeftLabelFor(Instant.now().minusSeconds(5)));
    assertEquals("", timeLeftLabelFor(null));
  }

  private String timeLeftLabelFor(Instant waitsUntil) {
    runOnFxThreadAndWait(() -> {
      matchWaiting.set(false);
      matchWaitsUntil.set(waitsUntil);
      matchWaiting.set(true);
    });
    return instance.timeLeftLabel.getText();
  }

  @Test
  public void testReturn() {
    runOnFxThreadAndWait(() -> instance.returnButton.fire());

    verify(gameRunner).returnToMatch();
    verify(gameRunner, never()).giveUpMatch();
  }

  @Test
  public void testGiveUp() {
    runOnFxThreadAndWait(() -> instance.giveUpButton.fire());

    verify(gameRunner).giveUpMatch();
    verify(gameRunner, never()).returnToMatch();
  }
}
