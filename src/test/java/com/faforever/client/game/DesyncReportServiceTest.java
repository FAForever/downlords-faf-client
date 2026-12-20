package com.faforever.client.game;

import com.faforever.client.api.FafApiAccessor;
import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.os.OsPosix;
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

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class DesyncReportServiceTest extends ServiceTest {

  private static final int GAME_ID = 424242;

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
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;

  @BeforeEach
  public void setUp() {
    lenient().when(operatingSystem.getLoggingDirectory()).thenReturn(logFolder);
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

    instance.onGameEnded(GAME_ID, "title");

    verifyNoInteractions(fafApiAccessor, notificationService);
  }

  @Test
  public void withTheSettingOnTheReportIsSentAndDeleted() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    forgedAlliancePrefs.setUploadDesyncReports(true);
    when(fafApiAccessor.uploadFile(anyString(), any(), any(), any())).thenReturn(Mono.empty());

    instance.onGameEnded(GAME_ID, "title");

    verify(fafApiAccessor).uploadFile(eq("/game/" + GAME_ID + "/desync/report"), eq(report), any(), any());
    assertFalse(Files.exists(report));
    verifyNoInteractions(notificationService);
  }

  @Test
  public void withTheSettingOffThePlayerIsAskedFirst() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFile(anyString(), any(), any(), any())).thenReturn(Mono.empty());

    instance.onGameEnded(GAME_ID, "title");

    verify(fafApiAccessor, never()).uploadFile(anyString(), any(), any(), any());
    ArgumentCaptor<PersistentNotification> captor = ArgumentCaptor.forClass(PersistentNotification.class);
    verify(notificationService).addNotification(captor.capture());
    assertEquals(1, captor.getValue().actions().size());
    assertTrue(Files.exists(report));

    captor.getValue().actions().getFirst().run();

    verify(fafApiAccessor).uploadFile(eq("/game/" + GAME_ID + "/desync/report"), eq(report), any(), any());
    assertFalse(Files.exists(report));
    verify(notificationService).addImmediateInfoNotification("game.desyncReport.sent", "title");
  }

  @Test
  public void aFailedUploadKeepsTheReport() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFile(anyString(), any(), any(), any())).thenReturn(
        Mono.error(new IllegalStateException("422")));

    instance.upload(GAME_ID, "title", report, true).block();

    assertTrue(Files.exists(report));
    verify(notificationService).addImmediateWarnNotification("game.desyncReport.failed", "title", report);
  }

  @Test
  public void aFailedUploadWithoutAskingShowsNothing() throws IOException {
    Path report = writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);
    when(fafApiAccessor.uploadFile(anyString(), any(), any(), any())).thenReturn(
        Mono.error(new IllegalStateException("503")));

    instance.upload(GAME_ID, "title", report, false).block();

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

    instance.upload(GAME_ID, "title", empty, false).block();
    instance.upload(GAME_ID, "title", large, true).block();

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
    when(fafApiAccessor.uploadFile(anyString(), any(), any(), any())).thenReturn(Mono.empty());

    instance.onGameEnded(GAME_ID, "title");

    verify(fafApiAccessor).uploadFile(anyString(), eq(newer), any(), any());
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

    instance.onGameEnded(GAME_ID, "title");

    for (int i = 0; i < count; i++) {
      boolean kept = i >= count - DesyncReportService.REPORTS_KEPT;
      assertEquals(kept, Files.exists(logFolder.resolve("desync_" + (1000 + i) + "_beat300_army0.zip")), "report " + i);
    }
    verifyNoInteractions(fafApiAccessor, notificationService);
  }

  @Test
  public void aReportGoneBeforeThePlayerSendsItSaysSo() {
    Path gone = logFolder.resolve("desync_" + GAME_ID + "_beat300_army0.zip");

    instance.upload(GAME_ID, "title", gone, true).block();

    verifyNoInteractions(fafApiAccessor);
    verify(notificationService).addImmediateWarnNotification("game.desyncReport.failed", "title", gone);
  }

  @Test
  public void aGameWithoutTitleIsNamedByItsId() throws IOException {
    writeReport("desync_" + GAME_ID + "_beat300_army0.zip", 10);

    instance.onGameEnded(GAME_ID, null);

    verify(i18n).get("game.desyncReport.ask", String.valueOf(GAME_ID));
  }
}
