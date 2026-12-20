package com.faforever.client.game;

import com.faforever.client.api.AccountMismatchException;
import com.faforever.client.api.FafApiAccessor;
import com.faforever.client.builders.PlayerInfoBuilder;
import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.os.OsPosix;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.test.ServiceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class DesyncReportServiceTest extends ServiceTest {

  private static final int GAME_ID = 424242;
  private static final int PLAYER_ID = 7;

  @TempDir
  public Path logFolder;

  @InjectMocks
  private DesyncReportService instance;

  @Mock
  private FafApiAccessor fafApiAccessor;
  @Mock
  private OsPosix operatingSystem;
  @Mock
  private NotificationService notificationService;
  @Mock
  private I18n i18n;
  @Mock
  private PlayerService playerService;
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;

  @BeforeEach
  public void setUp() {
    lenient().when(operatingSystem.getLoggingDirectory()).thenReturn(logFolder);
    signIn(PLAYER_ID);
    instance.uploadScheduler = Schedulers.immediate();
  }

  private void signIn(Integer playerId) {
    lenient().when(playerService.getCurrentPlayer())
             .thenReturn(playerId == null ? null : PlayerInfoBuilder.create().defaultValues().id(playerId).get());
  }

  private Path writeReport(String name, int bytes) throws IOException {
    Path file = logFolder.resolve(name);
    Files.write(file, new byte[bytes]);
    return file;
  }

  @Test
  public void findsTheNewestReportOfThatGameOnly() throws IOException {
    Path older = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    Path newer = writeReport("desync_" + GAME_ID + "_beat900_army0.zip", 10);
    Files.setLastModifiedTime(older, FileTime.fromMillis(1_000_000));
    Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000_000));
    writeReport("desync_" + GAME_ID + "1_beat300_army0.zip", 10);
    writeReport("desync_" + GAME_ID + "_beat300_army0.txt", 10);
    writeReport("game_" + GAME_ID + "_1.log", 10);

    assertEquals(Optional.of(newer), instance.findReport(GAME_ID));
  }

  @Test
  public void aMissingLogFolderHasNoReport() throws IOException {
    when(operatingSystem.getLoggingDirectory()).thenReturn(logFolder.resolve("missing"));

    assertEquals(Optional.empty(), instance.findReport(GAME_ID));
  }

  @Test
  public void aGameWithoutReportSendsAndAsksNothing() throws IOException {
    writeReport("desync_" + (GAME_ID + 1) + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);

    verifyNoInteractions(fafApiAccessor, notificationService);
  }

  @Test
  public void withTheSettingOnTheReportIsSentAndDeleted() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(Mono.empty());

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);

    verify(fafApiAccessor).uploadFileAs(eq(PLAYER_ID), eq("/game/" + GAME_ID + "/desync/report"), eq(report), any(), any());
    assertFalse(Files.exists(report));
    verifyNoInteractions(notificationService);
  }

  @Test
  public void withTheSettingOffThePlayerIsAskedFirst() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(Mono.empty());

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);

    verify(fafApiAccessor, never()).uploadFileAs(anyInt(), anyString(), any(), any(), any());
    ArgumentCaptor<PersistentNotification> captor = ArgumentCaptor.forClass(PersistentNotification.class);
    verify(notificationService).addNotification(captor.capture());
    assertEquals(1, captor.getValue().actions().size());
    assertTrue(Files.exists(report));

    captor.getValue().actions().getFirst().run();

    verify(fafApiAccessor).uploadFileAs(eq(PLAYER_ID), eq("/game/" + GAME_ID + "/desync/report"), eq(report), any(), any());
    assertFalse(Files.exists(report));
    verify(notificationService).addImmediateInfoNotification("game.desyncReport.sent", "title");
  }

  @Test
  public void aFailedUploadKeepsTheReport() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(
        Mono.error(new IllegalStateException("422")));

    instance.upload(GAME_ID, "title", report, PLAYER_ID, true).block();

    assertTrue(Files.exists(report));
    verify(notificationService).addImmediateWarnNotification("game.desyncReport.failed", "title", report);
  }

  @Test
  public void aFailedUploadWithoutAskingShowsNothing() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(
        Mono.error(new IllegalStateException("503")));

    instance.upload(GAME_ID, "title", report, PLAYER_ID, false).block();

    assertTrue(Files.exists(report));
    verifyNoInteractions(notificationService);
  }

  @Test
  public void reportsTheApiRefusesAreNotSent() throws IOException {
    Path empty = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 0);
    Path large = logFolder.resolve("desync_" + GAME_ID + "_beat900_army0.zip");
    try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
      file.setLength(DesyncReportService.MAX_REPORT_BYTES + 1);
    }

    instance.upload(GAME_ID, "title", empty, PLAYER_ID, false).block();
    instance.upload(GAME_ID, "title", large, PLAYER_ID, true).block();

    verifyNoInteractions(fafApiAccessor);
    assertTrue(Files.exists(empty));
    assertTrue(Files.exists(large));
    verify(notificationService).addImmediateWarnNotification("game.desyncReport.failed", "title", large);
  }

  @Test
  public void aSentReportTakesTheGamesOlderReportsWithIt() throws IOException {
    Path older = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    Path newer = writeReport("desync_" + GAME_ID + "_beat900_army0.zip", 10);
    Files.setLastModifiedTime(older, FileTime.fromMillis(1_000_000));
    Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000_000));
    Path otherGame = writeReport("desync_" + (GAME_ID + 1) + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(Mono.empty());

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);

    verify(fafApiAccessor).uploadFileAs(eq(PLAYER_ID), anyString(), eq(newer), any(), any());
    assertFalse(Files.exists(newer));
    assertFalse(Files.exists(older));
    assertTrue(Files.exists(otherGame));
  }

  @Test
  public void onlyTheNewestReportsAreKept() throws IOException {
    int count = DesyncReportService.REPORTS_KEPT + 3;
    for (int i = 0; i < count; i++) {
      Path report = writeReport("desync_" + (1000 + i) + "_beat300_army0.zip", 10);
      Files.setLastModifiedTime(report, FileTime.fromMillis(1_000_000L * (i + 1)));
    }

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);

    for (int i = 0; i < count; i++) {
      boolean kept = i >= count - DesyncReportService.REPORTS_KEPT;
      assertEquals(kept, Files.exists(logFolder.resolve("desync_" + (1000 + i) + "_beat300_army0.zip")), "report " + i);
    }
    verifyNoInteractions(fafApiAccessor, notificationService);
  }

  @Test
  public void aReportGoneBeforeThePlayerSendsItSaysSo() {
    Path gone = logFolder.resolve("desync_" + GAME_ID + "_beat300_army0.zip");

    instance.upload(GAME_ID, "title", gone, PLAYER_ID, true).block();

    verifyNoInteractions(fafApiAccessor);
    verify(notificationService).addImmediateWarnNotification("game.desyncReport.failed", "title", gone);
  }

  @Test
  public void aGameWithoutTitleIsNamedByItsId() throws IOException {
    writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);

    instance.onGameEnded(GAME_ID, null, PLAYER_ID);

    verify(i18n).get("game.desyncReport.ask", String.valueOf(GAME_ID), GAME_ID);
  }

  @Test
  public void gamesWithTheSameTitleKeepTheirOwnNotifications() throws IOException {
    writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    writeReport("desync_" + (GAME_ID + 1) + "_beat300_army0.zip", 10);
    Properties messages = new Properties();
    try (InputStream in = getClass().getResourceAsStream("/i18n/messages.properties")) {
      messages.load(in);
    }
    // The client's message source formats the text the same way
    MessageFormat ask = new MessageFormat(messages.getProperty("game.desyncReport.ask"), Locale.US);
    when(i18n.get(eq("game.desyncReport.ask"), any(Object[].class))).thenAnswer(invocation -> ask.format(
        Arrays.copyOfRange(invocation.getArguments(), 1, invocation.getArguments().length)));

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);
    instance.onGameEnded(GAME_ID + 1, "title", PLAYER_ID);

    ArgumentCaptor<PersistentNotification> captor = ArgumentCaptor.forClass(PersistentNotification.class);
    verify(notificationService, times(2)).addNotification(captor.capture());
    // NotificationService keeps persistent notifications in a TreeSet, which tells them apart by their text
    assertEquals(2, new TreeSet<>(captor.getAllValues()).size());
    assertTrue(captor.getAllValues().getFirst().text().contains("#" + GAME_ID + ")"),
               captor.getAllValues().getFirst().text());
  }

  @Test
  public void withTheSettingOnButThePlayerSignedOutThePlayerIsAsked() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);
    signIn(null);

    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);

    verifyNoInteractions(fafApiAccessor);
    verify(notificationService).addNotification(any(PersistentNotification.class));
    assertTrue(Files.exists(report));
  }

  @Test
  public void aSignInWhileTheReportWaitsSendsItUnderThatPlayerOnly() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(Mono.empty());
    signIn(null);
    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);
    ArgumentCaptor<PersistentNotification> captor = ArgumentCaptor.forClass(PersistentNotification.class);
    verify(notificationService).addNotification(captor.capture());

    signIn(PLAYER_ID);
    captor.getValue().actions().getFirst().run();

    verify(fafApiAccessor).uploadFileAs(eq(PLAYER_ID), anyString(), eq(report), any(), any());
    assertFalse(Files.exists(report));
  }

  @Test
  public void aGameStartedWithoutPlayerKeepsItsReport() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);

    instance.onGameEnded(GAME_ID, "title", null);

    verifyNoInteractions(fafApiAccessor, notificationService);
    assertTrue(Files.exists(report));
  }

  @Test
  public void anotherAccountCannotSendTheReport() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    instance.onGameEnded(GAME_ID, "title", PLAYER_ID);
    ArgumentCaptor<PersistentNotification> captor = ArgumentCaptor.forClass(PersistentNotification.class);
    verify(notificationService).addNotification(captor.capture());

    signIn(8);
    captor.getValue().actions().getFirst().run();
    signIn(null);
    captor.getValue().actions().getFirst().run();

    verifyNoInteractions(fafApiAccessor);
    assertTrue(Files.exists(report));
    verify(notificationService, times(2)).addImmediateWarnNotification("game.desyncReport.otherAccount", "title",
                                                                       report);
  }

  @Test
  public void aReportTheApiWouldTakeUnderAnotherAccountIsNotSent() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    // The account changed between the check here and the request: the token's user is not the one who played
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenReturn(
        Mono.error(new AccountMismatchException("another account")));

    instance.upload(GAME_ID, "title", report, PLAYER_ID, true).block();

    assertTrue(Files.exists(report));
    verify(notificationService).addImmediateWarnNotification("game.desyncReport.otherAccount", "title", report);
    verify(notificationService, never()).addImmediateWarnNotification(eq("game.desyncReport.failed"), any(Object[].class));
  }

  @Test
  public void aReportDeletedWhileReportsAreListedIsLeftOut() throws IOException {
    Path gone = logFolder.resolve("desync_" + (GAME_ID + 1) + "_beat300_army0.zip");
    assertTrue(DesyncReportService.lastModified(gone).isEmpty());
    Path folderNamedLikeOne = Files.createDirectory(logFolder.resolve("desync_" + GAME_ID + "_beat100_army0.zip"));
    assertTrue(DesyncReportService.lastModified(folderNamedLikeOne).isEmpty());
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);

    assertEquals(Optional.of(report), instance.findReport(GAME_ID));
  }

  @Test
  public void theUploadDoesNotHoldUpTheGamesEnd() throws Exception {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);
    instance.uploadScheduler = Schedulers.boundedElastic();
    CountDownLatch authorized = new CountDownLatch(1);
    // Like FafApiAccessor, which waits for authorization while it builds the request
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenAnswer(invocation -> {
      authorized.await();
      return Mono.empty();
    });

    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> instance.onGameEnded(GAME_ID, "title", PLAYER_ID));

    authorized.countDown();
    verify(fafApiAccessor, timeout(5000)).uploadFileAs(eq(PLAYER_ID), anyString(), eq(report), any(), any());
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (Files.exists(report) && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertFalse(Files.exists(report));
  }

  @Test
  public void aSentReportThatCannotBeDeletedSaysWhereItIs() throws IOException {
    Path asked = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    Path automatic = writeReport("desync_" + (GAME_ID + 1) + "_beat300_army0.zip", 10);
    // A folder that isn't empty can't be deleted on any system: put one where the report was while it is sent
    when(fafApiAccessor.uploadFileAs(anyInt(), anyString(), any(), any(), any())).thenAnswer(invocation -> {
      Path sent = invocation.getArgument(2);
      Files.delete(sent);
      Files.createDirectory(sent);
      Files.write(sent.resolve("held"), new byte[1]);
      return Mono.empty();
    });

    instance.upload(GAME_ID, "title", asked, PLAYER_ID, true).block();
    // Also when the setting sent it without asking: nothing else would ever remove it
    instance.upload(GAME_ID + 1, "title", automatic, PLAYER_ID, false).block();

    assertTrue(Files.exists(asked));
    assertTrue(Files.exists(automatic));
    verify(notificationService, times(2)).addImmediateWarnNotification("game.desyncReport.sentNotDeleted", "title",
                                                                       logFolder);
    verify(notificationService, never()).addImmediateInfoNotification(anyString(), any());
  }
}
