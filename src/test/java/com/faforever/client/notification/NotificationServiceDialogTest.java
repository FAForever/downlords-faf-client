package com.faforever.client.notification;

import com.faforever.client.i18n.I18n;
import com.faforever.client.reporting.ReportingService;
import com.faforever.client.test.PlatformTest;
import com.faforever.client.theme.UiService;
import com.faforever.client.ui.StageHolder;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.testfx.util.WaitForAsyncUtils;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

public class NotificationServiceDialogTest extends PlatformTest {

  @InjectMocks
  private NotificationService instance;
  @Mock
  private UiService uiService;
  @Mock
  private ReportingService reportingService;
  @Mock
  private I18n i18n;
  @Mock
  private ToastDisplayer toastDisplayer;

  private final ImmediateNotificationController first = new ImmediateNotificationController();
  private final ImmediateNotificationController second = new ImmediateNotificationController();

  /** The toolkit, which all tests share, otherwise ends with the last window. */
  @BeforeAll
  public static void keepPlatform() {
    Platform.setImplicitExit(false);
  }

  @BeforeEach
  public void setUp() throws Exception {
    loadFxml("theme/immediate_notification.fxml", _ -> first);
    loadFxml("theme/immediate_notification.fxml", _ -> second);
    when(uiService.loadFxml("theme/immediate_notification.fxml")).thenReturn(first, second);
  }

  /** Without an owner window, which other tests set. */
  private void show(ImmediateNotification notification) {
    fxApplicationThreadExecutor.executeAndWait(() -> {
      try (MockedStatic<StageHolder> stageHolder = mockStatic(StageHolder.class)) {
        stageHolder.when(StageHolder::getStage).thenReturn(null);
        instance.addNotification(notification);
      }
    });
  }

  private static boolean isOpen(ImmediateNotificationController controller) {
    return controller.getDialogLayout().getScene() != null && controller.getDialogLayout()
                                                                        .getScene()
                                                                        .getWindow()
                                                                        .isShowing();
  }

  private static void waitUntilClosed(ImmediateNotificationController controller) throws Exception {
    WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> !isOpen(controller));
  }

  @Test
  public void testRemovingAnImmediateNotificationClosesItsDialogAlone() throws Exception {
    // Equal, but two dialogs
    ImmediateNotification notification = new ImmediateNotification("title", "text", Severity.WARN, List.of());
    ImmediateNotification other = new ImmediateNotification("title", "text", Severity.WARN, List.of());
    show(notification);
    show(other);
    waitFxEvents();
    assertTrue(isOpen(first));
    assertTrue(isOpen(second));

    instance.removeNotification(notification);

    waitUntilClosed(first);
    assertTrue(isOpen(second));

    instance.removeNotification(other);
    waitUntilClosed(second);
    instance.removeNotification(other);
    waitFxEvents();
    assertFalse(isOpen(second));
  }

  @Test
  public void testANotificationIsShownAgainAfterItsDialogWasRemoved() throws Exception {
    ImmediateNotification notification = new ImmediateNotification("title", "text", Severity.WARN, List.of());
    show(notification);
    instance.removeNotification(notification);
    show(notification);

    waitUntilClosed(first);
    assertTrue(isOpen(second));

    instance.removeNotification(notification);
    waitUntilClosed(second);
  }
}
