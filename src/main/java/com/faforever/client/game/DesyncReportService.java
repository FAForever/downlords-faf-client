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
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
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
  /** As many reports as the log folder keeps game logs; older ones are deleted when a game ends. */
  @VisibleForTesting
  static final int REPORTS_KEPT = 10;
  private static final String REPORT_PREFIX = "desync_";
  private static final String REPORT_SUFFIX = ".zip";

  private final FafApiAccessor fafApiAccessor;
  private final OperatingSystem operatingSystem;
  private final ForgedAlliancePrefs forgedAlliancePrefs;
  private final NotificationService notificationService;
  private final I18n i18n;

  /**
   * Where uploads are built and sent: building one waits until the API is authorized, which must not hold up the game's
   * end or the UI.
   */
  @VisibleForTesting
  Scheduler uploadScheduler = Schedulers.boundedElastic();

  /**
   * Called once the game process has exited, so the report is complete, and only while the account that played the game
   * is signed in. Does nothing if the game left no report.
   */
  public void onGameEnded(int gameId) {
    Optional<Path> report;
    try {
      deleteOldReports();
      report = findReport(gameId);
    } catch (IOException | UncheckedIOException e) {
      log.warn("Could not look for a desync report of game {}", gameId, e);
      return;
    }
    report.ifPresent(path -> {
      if (forgedAlliancePrefs.isUploadDesyncReports()) {
        upload(gameId, path, false).subscribe();
      } else {
        askToUpload(gameId, path);
      }
    });
  }

  @VisibleForTesting
  Optional<Path> findReport(int gameId) throws IOException {
    return reports(REPORT_PREFIX + gameId + "_").stream().findFirst();
  }

  /**
   * Reports whose name starts with {@code prefix}, newest first. A report deleted while they are listed (an upload of
   * another game finishing) is left out.
   */
  private List<Path> reports(String prefix) throws IOException {
    Path folder = operatingSystem.getLoggingDirectory();
    if (!Files.isDirectory(folder)) {
      return List.of();
    }
    try (Stream<Path> files = Files.list(folder)) {
      return files.filter(file -> {
                    String name = file.getFileName().toString();
                    return name.startsWith(prefix) && name.endsWith(REPORT_SUFFIX);
                  })
                  .flatMap(file -> lastModified(file).map(time -> new FoundReport(file, time)).stream())
                  .sorted(Comparator.comparingLong(FoundReport::lastModified).reversed())
                  .map(FoundReport::file)
                  .toList();
    }
  }

  private record FoundReport(Path file, long lastModified) {}

  private void deleteOldReports() throws IOException {
    List<Path> all = reports(REPORT_PREFIX);
    all.stream().skip(REPORTS_KEPT).forEach(DesyncReportService::delete);
  }

  /** Notifications are told apart by their text, so it names the game's id. */
  private void askToUpload(int gameId, Path report) {
    notificationService.addNotification(
        new PersistentNotification(i18n.get("game.desyncReport.ask", gameId), Severity.INFO,
                                   List.of(new Action(i18n.get("game.desyncReport.send"),
                                                      () -> upload(gameId, report, true).subscribe()))));
  }

  /** Uploads the report and deletes it once the API has stored it. A report that isn't sent stays where it is. */
  @VisibleForTesting
  Mono<Void> upload(int gameId, Path report, boolean askedByPlayer) {
    long size;
    try {
      size = Files.size(report);
    } catch (IOException e) {
      log.warn("Could not read the desync report `{}`", report, e);
      if (askedByPlayer) {
        notificationService.addImmediateWarnNotification("game.desyncReport.failed", gameId, report);
      }
      return Mono.empty();
    }
    if (size == 0 || size > MAX_REPORT_BYTES) {
      log.warn("Desync report `{}` has {} bytes, which the API doesn't take", report, size);
      if (askedByPlayer) {
        notificationService.addImmediateWarnNotification("game.desyncReport.failed", gameId, report);
      }
      return Mono.empty();
    }

    // uploadFile waits for API authorization before it returns, so it is called on uploadScheduler, not here
    return Mono.defer(() -> fafApiAccessor.uploadFile("/game/" + gameId + "/desync/report", report,
                                                      (written, total) -> {}, Map.of()))
               .subscribeOn(uploadScheduler)
               .doOnSuccess(ignored -> onSent(gameId, report, size, askedByPlayer))
               .doOnError(throwable -> {
                 log.warn("Could not send the desync report `{}` of game {}", report, gameId, throwable);
                 if (askedByPlayer) {
                   notificationService.addImmediateWarnNotification("game.desyncReport.failed", gameId, report);
                 }
               })
               // Callers only subscribe(): an error left in the chain would reach a subscriber without an error handler
               .onErrorComplete();
  }

  /** A report that can't be deleted is named whether or not the player asked to send it: it would stay for good. */
  private void onSent(int gameId, Path report, long size, boolean askedByPlayer) {
    log.info("Desync report of game {} sent ({} bytes)", gameId, size);
    if (!deleteReportsOfGame(gameId, report)) {
      notificationService.addImmediateWarnNotification("game.desyncReport.sentNotDeleted", gameId, report.getParent());
    } else if (askedByPlayer) {
      notificationService.addImmediateInfoNotification("game.desyncReport.sent", gameId);
    }
  }

  /**
   * The API keeps one report per player and game, so older reports of the same game are of no use either. False if one
   * of them is still there.
   */
  private boolean deleteReportsOfGame(int gameId, Path report) {
    boolean deleted = delete(report);
    try {
      for (Path other : reports(REPORT_PREFIX + gameId + "_")) {
        deleted &= delete(other);
      }
    } catch (IOException | UncheckedIOException e) {
      log.warn("Could not look for other desync reports of game {}", gameId, e);
      return false;
    }
    return deleted;
  }

  private static boolean delete(Path report) {
    try {
      Files.deleteIfExists(report);
      return true;
    } catch (IOException e) {
      log.warn("Could not delete the desync report `{}`", report, e);
      return false;
    }
  }

  /** Empty for a file that is not a regular file, or no longer there. */
  @VisibleForTesting
  static Optional<Long> lastModified(Path file) {
    try {
      BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
      return attributes.isRegularFile() ? Optional.of(attributes.lastModifiedTime().toMillis()) : Optional.empty();
    } catch (IOException e) {
      log.debug("Desync report `{}` left out: it can't be read", file, e);
      return Optional.empty();
    }
  }
}
