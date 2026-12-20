package com.faforever.client.game;

import com.faforever.client.api.FafApiAccessor;
import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.Action;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.PersistentNotification;
import com.faforever.client.notification.Severity;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.google.common.annotations.VisibleForTesting;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Sends the desync report a game leaves in the log folder to the FAF API, which keeps one per player and game. A game
 * that supports it writes {@code desync_<game id>_<anything>.zip} next to its log after a desync. The report is sent
 * only with the player's consent: the setting, or the "Send report" action of the notification shown otherwise.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DesyncReportService {

  /** The API refuses larger reports. */
  @VisibleForTesting
  static final long MAX_REPORT_BYTES = 10L * 1024 * 1024;

  private final FafApiAccessor fafApiAccessor;
  private final OperatingSystem operatingSystem;
  private final ForgedAlliancePrefs forgedAlliancePrefs;
  private final NotificationService notificationService;
  private final I18n i18n;

  /**
   * Called once the game process has exited, so the report is complete. Does nothing if the game left no report.
   */
  public void onGameEnded(int gameId, String gameTitle) {
    Optional<Path> report;
    try {
      report = findReport(gameId);
    } catch (IOException | UncheckedIOException e) {
      log.warn("Could not look for a desync report of game {}", gameId, e);
      return;
    }
    report.ifPresent(path -> {
      String title = gameTitle == null ? String.valueOf(gameId) : gameTitle;
      if (forgedAlliancePrefs.isUploadDesyncReports()) {
        upload(gameId, title, path, false).subscribe();
      } else {
        askToUpload(gameId, title, path);
      }
    });
  }

  @VisibleForTesting
  Optional<Path> findReport(int gameId) throws IOException {
    Path folder = operatingSystem.getLoggingDirectory();
    if (!Files.isDirectory(folder)) {
      return Optional.empty();
    }
    String prefix = "desync_" + gameId + "_";
    try (Stream<Path> files = Files.list(folder)) {
      return files.filter(file -> {
        String name = file.getFileName().toString();
        return name.startsWith(prefix) && name.endsWith(".zip") && Files.isRegularFile(file);
      }).max(Comparator.comparing(DesyncReportService::lastModified));
    }
  }

  private void askToUpload(int gameId, String title, Path report) {
    notificationService.addNotification(
        new PersistentNotification(i18n.get("game.desyncReport.ask", title), Severity.INFO,
                                   List.of(new Action(i18n.get("game.desyncReport.send"),
                                                      () -> upload(gameId, title, report, true).subscribe()))));
  }

  /**
   * Uploads the report and deletes it once the API has stored it. A failed upload leaves the file where it is.
   */
  @VisibleForTesting
  Mono<Void> upload(int gameId, String title, Path report, boolean askedByPlayer) {
    long size;
    try {
      size = Files.size(report);
    } catch (IOException e) {
      log.warn("Could not read the desync report `{}`", report, e);
      return Mono.empty();
    }
    if (size == 0 || size > MAX_REPORT_BYTES) {
      log.warn("Desync report `{}` has {} bytes, which the API doesn't take", report, size);
      if (askedByPlayer) {
        notificationService.addImmediateWarnNotification("game.desyncReport.failed", title, report);
      }
      return Mono.empty();
    }

    return fafApiAccessor.uploadFile("/game/" + gameId + "/desync/report", report, (written, total) -> {}, Map.of())
                         .then(Mono.fromRunnable(() -> {
                           log.info("Desync report of game {} sent ({} bytes)", gameId, size);
                           delete(report);
                           if (askedByPlayer) {
                             notificationService.addImmediateInfoNotification("game.desyncReport.sent", title);
                           }
                         }))
                         .then()
                         .onErrorResume(throwable -> {
                           log.warn("Could not send the desync report `{}` of game {}", report, gameId, throwable);
                           if (askedByPlayer) {
                             notificationService.addImmediateWarnNotification("game.desyncReport.failed", title,
                                                                              report);
                           }
                           return Mono.empty();
                         });
  }

  private static void delete(Path report) {
    try {
      Files.deleteIfExists(report);
    } catch (IOException e) {
      log.warn("Could not delete the sent desync report `{}`", report, e);
    }
  }

  private static long lastModified(Path file) {
    try {
      return Files.getLastModifiedTime(file).toMillis();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
