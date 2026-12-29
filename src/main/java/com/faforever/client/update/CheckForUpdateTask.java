package com.faforever.client.update;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.i18n.I18n;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsMac;
import com.faforever.client.os.OsPosix;
import com.faforever.client.os.OsUnknown;
import com.faforever.client.os.OsWindows;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.task.CompletableTask;
import com.faforever.client.update.ClientConfiguration.ReleaseInfo;
import com.faforever.client.util.FileSizeReader;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.net.URL;

@Component
@Slf4j
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class CheckForUpdateTask extends CompletableTask<UpdateInfo> {

  private final I18n i18n;
  private final PreferencesService preferencesService;
  private final FileSizeReader fileSizeReader;
  private final OperatingSystem operatingSystem;
  private final ClientProperties clientProperties;

  public CheckForUpdateTask(I18n i18n, PreferencesService preferencesService, FileSizeReader fileSizeReader,
                            OperatingSystem operatingSystem, ClientProperties clientProperties) {
    super(Priority.LOW);
    this.i18n = i18n;
    this.preferencesService = preferencesService;
    this.fileSizeReader  = fileSizeReader;
    this.operatingSystem = operatingSystem;
    this.clientProperties = clientProperties;
  }

  @Override
  protected UpdateInfo call() throws Exception {
    updateTitle(i18n.get("clientUpdateCheckTask.title"));
    log.info("Checking for client update");

    return preferencesService.getRemotePreferencesAsync().thenApply(clientConfiguration -> {
      ReleaseInfo latestRelease = clientConfiguration.getLatestRelease();
      String version = latestRelease.getVersion();

      URL downloadUrl = switch (operatingSystem) {
        case OsWindows osWindows -> latestRelease.getWindowsUrl();
        case OsPosix osPosix -> latestRelease.getLinuxUrl();
        // No auto-update on macOS yet — Mac users rebuild from source.
        case OsMac osMac -> null;
        case OsUnknown osUnknown -> null;
      };

      if (downloadUrl == null) {
        return null;
      }

      URL regionalUrl = clientProperties.inRegion(downloadUrl);
      int fileSize = fileSizeReader.getFileSize(regionalUrl).join();
      if (fileSize < 0 && !regionalUrl.toExternalForm().equals(downloadUrl.toExternalForm())) {
        fileSize = fileSizeReader.getFileSize(downloadUrl).join();
      }

      return new UpdateInfo(
          version,
          downloadUrl.getFile().substring(downloadUrl.getFile().lastIndexOf('/') + 1),
          downloadUrl,
          fileSize,
          latestRelease.getReleaseNotesUrl(),
          false
      );
    }).join();
  }
}
