package com.faforever.client.map.generator;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.i18n.I18n;
import com.faforever.client.task.CompletableTask;
import com.faforever.client.update.GitHubAssets;
import com.faforever.client.update.GitHubRelease;
import com.faforever.commons.io.ByteCopier;
import com.google.common.annotations.VisibleForTesting;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@Slf4j
public class DownloadMapGeneratorTask extends CompletableTask<Void> {

  private static final Duration RELEASE_QUERY_TIMEOUT = Duration.ofSeconds(30);

  private final MapGeneratorService mapGeneratorService;
  private final ClientProperties clientProperties;
  private final I18n i18n;
  private final PlatformService platformService;
  private final WebClient defaultWebClient;

  @Setter
  @Getter
  @VisibleForTesting
  private ComparableVersion version;

  @Autowired
  public DownloadMapGeneratorTask(MapGeneratorService mapGeneratorService, ClientProperties clientProperties, I18n i18n,
                                  PlatformService platformService, WebClient defaultWebClient) {
    super(Priority.HIGH);

    this.mapGeneratorService = mapGeneratorService;
    this.clientProperties = clientProperties;
    this.i18n = i18n;
    this.platformService = platformService;
    this.defaultWebClient = defaultWebClient;
  }

  @Override
  protected Void call() throws Exception {
    Objects.requireNonNull(version, "Version hasn't been set.");

    updateTitle(i18n.get("game.mapGeneration.downloadGenerator.title", version));

    Optional<NativeGeneratorPlatform> nativePlatform = mapGeneratorService.getNativeGeneratorPlatform();
    Optional<GitHubAssets> nativeAsset = nativePlatform.flatMap(this::findNativeAsset);
    if (nativePlatform.isPresent() && nativeAsset.isPresent()) {
      try {
        downloadNativeGenerator(nativePlatform.get(), nativeAsset.get());
        return null;
      } catch (Exception e) {
        log.warn("Could not install standalone map generator `{}`, falling back to jar", version, e);
      }
    } else {
      log.info("No standalone map generator `{}` available for this platform, using jar", version);
    }

    downloadJar();
    return null;
  }

  private Optional<GitHubAssets> findNativeAsset(NativeGeneratorPlatform platform) {
    String assetName = platform.getAssetName(version);
    try {
      return defaultWebClient.get()
                             .uri(String.format(clientProperties.getMapGenerator().getQueryReleaseUrlFormat(), version))
                             .accept(MediaType.parseMediaType("application/vnd.github.v3+json"))
                             .retrieve()
                             .bodyToMono(GitHubRelease.class)
                             .flatMapIterable(GitHubRelease::getAssets)
                             .filter(asset -> assetName.equals(asset.getName()))
                             .next()
                             .blockOptional(RELEASE_QUERY_TIMEOUT);
    } catch (Exception e) {
      log.warn("Could not query release assets of map generator `{}`", version, e);
      return Optional.empty();
    }
  }

  private void downloadNativeGenerator(NativeGeneratorPlatform platform, GitHubAssets asset) throws IOException {
    Path targetDirectory = mapGeneratorService.getNativeGeneratorDirectory(version);
    Path parentDirectory = Files.createDirectories(targetDirectory.getParent());
    Path tempArchive = Files.createTempFile(parentDirectory, "generator", platform.getArchiveExtension());
    Path tempDirectory = null;

    try {
      log.info("Downloading standalone map generator from `{}`", asset.getBrowserDownloadUrl());
      download(asset.getBrowserDownloadUrl(), tempArchive);

      tempDirectory = Files.createTempDirectory(parentDirectory, "generator");
      log.info("Extracting standalone map generator to `{}`", tempDirectory);
      extract(tempArchive, tempDirectory, platform);

      Path launcher = tempDirectory.resolve(platform.getLauncherPath());
      if (!Files.isRegularFile(launcher)) {
        throw new IOException("Launcher `" + platform.getLauncherPath() + "` not found in " + asset.getName());
      }
      setExecutableBits(tempDirectory, launcher);

      if (Files.exists(targetDirectory)) {
        FileSystemUtils.deleteRecursively(targetDirectory);
      }
      Files.move(tempDirectory, targetDirectory);
      log.info("Installed standalone map generator `{}` to `{}`", version, targetDirectory);
    } finally {
      deleteQuietly(tempArchive);
      if (tempDirectory != null) {
        deleteQuietly(tempDirectory);
      }
    }
  }

  private void downloadJar() throws IOException {
    URL url = URI.create(String.format(clientProperties.getMapGenerator().getDownloadUrlFormat(), version)).toURL();

    Path targetFile = mapGeneratorService.getGeneratorJarPath(version);
    Files.createDirectories(targetFile.getParent());
    Path tempFile = Files.createTempFile(targetFile.getParent(), "generator", null);

    try {
      download(url, tempFile);
      Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      deleteQuietly(tempFile);
    }

    platformService.setUnixExecutableAndWritableBits(targetFile);
  }

  private void download(URL url, Path targetFile) throws IOException {
    URLConnection urlConnection = url.openConnection();
    try (
        InputStream inputStream = urlConnection.getInputStream();
        OutputStream outputStream = Files.newOutputStream(targetFile)
    ) {
      ByteCopier.from(inputStream)
                .to(outputStream)
                .totalBytes(urlConnection.getContentLengthLong())
                .listener(this::updateProgress)
                .copy();
    }
  }

  @VisibleForTesting
  static void extract(Path archive, Path targetDirectory, NativeGeneratorPlatform platform) throws IOException {
    Path normalizedTarget = targetDirectory.toAbsolutePath().normalize();
    try (
        InputStream fileInputStream = new BufferedInputStream(Files.newInputStream(archive));
        ArchiveInputStream<? extends ArchiveEntry> archiveInputStream = platform.isZip() ? new ZipArchiveInputStream(
            fileInputStream) : new TarArchiveInputStream(new GzipCompressorInputStream(fileInputStream))
    ) {
      ArchiveEntry entry;
      while ((entry = archiveInputStream.getNextEntry()) != null) {
        if (!archiveInputStream.canReadEntryData(entry)) {
          throw new IOException("Cannot read archive entry `" + entry.getName() + "`");
        }
        Path entryPath = normalizedTarget.resolve(entry.getName()).normalize();
        if (!entryPath.startsWith(normalizedTarget)) {
          throw new IOException("Archive entry `" + entry.getName() + "` is outside of the target directory");
        }
        if (entry.isDirectory()) {
          Files.createDirectories(entryPath);
        } else {
          Files.createDirectories(entryPath.getParent());
          Files.copy(archiveInputStream, entryPath, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  /**
   * The release archives do not preserve unix file modes, so the launcher and the binaries of the bundled runtime need
   * to be made executable.
   */
  private void setExecutableBits(Path extractedDirectory, Path launcher) throws IOException {
    platformService.setUnixExecutableAndWritableBits(launcher);
    try (Stream<Path> files = Files.walk(extractedDirectory)) {
      for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
        Path parent = file.getParent();
        boolean inBinDirectory = parent != null && parent.getFileName().toString().equals("bin");
        if (inBinDirectory || file.getFileName().toString().equals("jspawnhelper")) {
          platformService.setUnixExecutableAndWritableBits(file);
        }
      }
    }
  }

  private static void deleteQuietly(Path path) {
    try {
      FileSystemUtils.deleteRecursively(path);
    } catch (IOException e) {
      log.warn("Could not delete temporary file: `{}`", path, e);
    }
  }
}
