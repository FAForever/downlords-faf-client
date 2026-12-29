package com.faforever.client.update;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.i18n.I18n;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.client.task.CompletableTask;
import com.faforever.client.task.ResourceLocks;
import com.faforever.commons.io.ByteCopier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@Slf4j
public class DownloadUpdateTask extends CompletableTask<Path> {

  private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
  private static final int READ_TIMEOUT_MILLIS = 30_000;

  private final I18n i18n;
  private final DataPrefs dataPrefs;
  private final ClientProperties clientProperties;

  private UpdateInfo updateInfo;

  @Autowired
  public DownloadUpdateTask(I18n i18n, DataPrefs dataPrefs, ClientProperties clientProperties) {
    super(Priority.MEDIUM);

    this.i18n = i18n;
    this.dataPrefs = dataPrefs;
    this.clientProperties = clientProperties;
  }

  @Override
  protected Path call() throws Exception {
    updateTitle(i18n.get("clientUpdateDownloadTask.title"));
    Path updateDirectory = dataPrefs.getCacheDirectory().resolve("update");
    Path targetFile = updateDirectory.resolve(updateInfo.fileName());
    Files.createDirectories(targetFile.getParent());

    Path tempFile = Files.createTempFile(targetFile.getParent(), "update", null);

    URL url = updateInfo.url();
    URL regionalUrl = clientProperties.inRegion(url);

    ResourceLocks.acquireDownloadLock();
    try {
      try {
        download(regionalUrl, tempFile);
      } catch (IOException e) {
        if (regionalUrl.toExternalForm().equals(url.toExternalForm())) {
          throw e;
        }
        // An update may be required to log in, so a region that lacks it must not be the only source
        log.warn("Could not download the update in the selected region, trying `{}`", url, e);
        download(url, tempFile);
      }

      Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      ResourceLocks.freeDownloadLock();
      try {
        Files.deleteIfExists(tempFile);
      } catch (IOException e) {
        log.warn("Could not delete temporary file: " + tempFile.toAbsolutePath(), e);
      }
    }

    return targetFile;
  }

  private void download(URL url, Path file) throws IOException {
    URLConnection connection = url.openConnection();
    connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
    connection.setReadTimeout(READ_TIMEOUT_MILLIS);
    try (InputStream inputStream = connection.getInputStream(); OutputStream outputStream = Files.newOutputStream(file)) {
      ByteCopier.from(inputStream)
                .to(outputStream)
                .totalBytes(updateInfo.size())
                .listener(this::updateProgress)
                .copy();
    }
  }

  public void setUpdateInfo(UpdateInfo updateInfo) {
    this.updateInfo = updateInfo;
  }
}
