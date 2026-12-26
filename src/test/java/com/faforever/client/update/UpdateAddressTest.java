package com.faforever.client.update;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.i18n.I18n;
import com.faforever.client.os.OsWindows;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.test.ServiceTest;
import com.faforever.client.update.ClientConfiguration.ReleaseInfo;
import com.faforever.client.util.FileSizeReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.Spy;

import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The client config names the usual address of the update, the client opens it at the one of its region. */
public class UpdateAddressTest extends ServiceTest {

  @TempDir
  public Path tempDirectory;

  @Mock
  private I18n i18n;
  @Mock
  private PreferencesService preferencesService;
  @Mock
  private FileSizeReader fileSizeReader;
  @Spy
  private DataPrefs dataPrefs;
  @Spy
  private ClientProperties clientProperties;

  @Test
  public void testSizeIsReadInTheRegion() throws Exception {
    clientProperties.setRegion(ServerRegion.RUSSIA);
    ReleaseInfo release = new ReleaseInfo();
    release.setVersion("v1");
    release.setWindowsUrl(URI.create("https://downloads.faforever.com/faf-client/a.exe").toURL());
    ClientConfiguration configuration = new ClientConfiguration();
    configuration.setLatestRelease(release);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(CompletableFuture.completedFuture(configuration));
    URL regional = URI.create("https://downloads.ru.faforever.com/faf-client/a.exe").toURL();
    when(fileSizeReader.getFileSize(regional)).thenReturn(CompletableFuture.completedFuture(123));

    UpdateInfo update = new CheckForUpdateTask(i18n, preferencesService, fileSizeReader, new OsWindows(),
                                               clientProperties).call();

    assertEquals(123, update.size());
  }

  @Test
  public void testUpdateIsDownloadedInTheRegion() throws Exception {
    Path served = Files.writeString(tempDirectory.resolve("served"), "update");
    URL usual = URI.create("https://downloads.faforever.com/faf-client/a.exe").toURL();
    doReturn(served.toUri().toURL()).when(clientProperties).inRegion(usual);
    dataPrefs.setBaseDataDirectory(tempDirectory);
    DownloadUpdateTask task = new DownloadUpdateTask(i18n, dataPrefs, clientProperties);
    task.setUpdateInfo(new UpdateInfo("v1", "a.exe", usual, 6, null, false));

    Path downloaded = task.call();

    verify(clientProperties).inRegion(usual);
    assertEquals("update", Files.readString(downloaded));
  }
}
