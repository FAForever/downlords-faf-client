package com.faforever.client.map.generator;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.i18n.I18n;
import com.faforever.client.test.ServiceTest;
import org.apache.commons.compress.archivers.ArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DownloadMapGeneratorTaskTest extends ServiceTest {

  @TempDir
  public Path tempDirectory;
  public Path downloadDirectory;
  public Path sourceDirectory;

  private DownloadMapGeneratorTask instance;

  @Mock
  private I18n i18n;
  @Mock
  private PlatformService platformService;
  @Mock
  private MapGeneratorService mapGeneratorService;

  private ClientProperties clientProperties;

  @BeforeEach
  public void setUp() throws Exception {
    clientProperties = new ClientProperties();
    downloadDirectory = Files.createDirectories(tempDirectory.resolve("download"));
    sourceDirectory = Files.createDirectories(tempDirectory.resolve("source"));

    instance = new DownloadMapGeneratorTask(mapGeneratorService, clientProperties, i18n, platformService,
                                            WebClient.builder().build());
  }

  @Test
  public void testCallWithoutVersionThrowsException() throws Exception {
    assertEquals("Version hasn't been set.", assertThrows(NullPointerException.class, () -> instance.call()).getMessage());
  }

  @Disabled("Cannot delete the temp directory")
  @Test
  public void testCall() throws Exception {
    ComparableVersion version = new ComparableVersion("");
    instance.setVersion(version);//mock version to prevent a subdirectory with the name of the version
    when(mapGeneratorService.getGeneratorExecutablePath(version)).thenReturn(downloadDirectory);

    File generatorFile = Files.createFile(sourceDirectory.resolve("NeroxisGenMock.jar")).toFile();
    clientProperties.getMapGenerator().setDownloadUrlFormat(generatorFile.toURI().toURL() + "%1$s");
    instance.call();

    assertThat(List.of(Objects.requireNonNull(Files.list(downloadDirectory))), contains(downloadDirectory.resolve(String.format(MapGeneratorService.GENERATOR_EXECUTABLE_FILENAME, "")).toFile()));
    verify(platformService).setUnixExecutableAndWritableBits(any());
  }

  @Test
  public void testExtractTarGz() throws Exception {
    Path archive = tempDirectory.resolve("generator.tar.gz");
    try (
        OutputStream outputStream = Files.newOutputStream(archive);
        TarArchiveOutputStream tarOutputStream = new TarArchiveOutputStream(
            new GzipCompressorOutputStream(outputStream))
    ) {
      tarOutputStream.putArchiveEntry(new TarArchiveEntry("bin/"));
      tarOutputStream.closeArchiveEntry();
      writeEntry(tarOutputStream, new TarArchiveEntry("bin/neroxis-generator"), "launcher");
      writeEntry(tarOutputStream, new TarArchiveEntry("lib/app/neroxis-generator.cfg"), "cfg");
    }

    Path target = Files.createDirectories(tempDirectory.resolve("extracted"));
    DownloadMapGeneratorTask.extract(archive, target, NativeGeneratorPlatform.LINUX_X64);

    assertEquals("launcher", Files.readString(target.resolve(NativeGeneratorPlatform.LINUX_X64.getLauncherPath())));
    assertEquals("cfg", Files.readString(target.resolve("lib/app/neroxis-generator.cfg")));
  }

  @Test
  public void testExtractZip() throws Exception {
    Path archive = tempDirectory.resolve("generator.zip");
    try (ZipArchiveOutputStream zipOutputStream = new ZipArchiveOutputStream(Files.newOutputStream(archive))) {
      writeEntry(zipOutputStream, new ZipArchiveEntry("neroxis-generator.exe"), "launcher");
      writeEntry(zipOutputStream, new ZipArchiveEntry("app/neroxis-generator.cfg"), "cfg");
    }

    Path target = Files.createDirectories(tempDirectory.resolve("extracted"));
    DownloadMapGeneratorTask.extract(archive, target, NativeGeneratorPlatform.WINDOWS_X64);

    assertEquals("launcher", Files.readString(target.resolve(NativeGeneratorPlatform.WINDOWS_X64.getLauncherPath())));
    assertTrue(Files.exists(target.resolve("app/neroxis-generator.cfg")));
  }

  @Test
  public void testExtractRejectsEntriesOutsideTarget() throws Exception {
    Path archive = tempDirectory.resolve("generator.zip");
    try (ZipArchiveOutputStream zipOutputStream = new ZipArchiveOutputStream(Files.newOutputStream(archive))) {
      writeEntry(zipOutputStream, new ZipArchiveEntry("../evil.txt"), "evil");
    }

    Path target = Files.createDirectories(tempDirectory.resolve("extracted"));
    assertThrows(IOException.class,
                 () -> DownloadMapGeneratorTask.extract(archive, target, NativeGeneratorPlatform.WINDOWS_X64));
    assertTrue(Files.notExists(tempDirectory.resolve("evil.txt")));
  }

  private static <E extends org.apache.commons.compress.archivers.ArchiveEntry> void writeEntry(
      ArchiveOutputStream<E> outputStream, E entry, String content) throws IOException {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    if (entry instanceof TarArchiveEntry tarArchiveEntry) {
      tarArchiveEntry.setSize(bytes.length);
    }
    outputStream.putArchiveEntry(entry);
    outputStream.write(bytes);
    outputStream.closeArchiveEntry();
  }
}
