package com.faforever.client.fa.relay.ice;

import com.faforever.client.config.CacheNames;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsPosix;
import com.faforever.client.os.OsWindows;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.client.task.TaskService;
import com.faforever.client.update.GitHubRelease;
import com.faforever.client.update.Version;
import com.google.common.annotations.VisibleForTesting;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Lazy
@Service
@Slf4j
@RequiredArgsConstructor
public class IceService {

  private static final String ICE_ADAPTER_JAR_FILENAME_FORMAT = "faf-ice-adapter-%s.jar";
  private static final Pattern ICE_ADAPTER_JAR_FILENAME_PATTERN = Pattern.compile("faf-ice-adapter-(.+)\\.jar");
  private static final String JUICE_WINDOWS_FILENAME_FORMAT = "juice-ice-adapter-%s-windows.exe";
  private static final Pattern JUICE_WINDOWS_FILENAME_PATTERN = Pattern.compile("juice-ice-adapter-(.+)-windows\\.exe");
  private static final String JUICE_LINUX_FILENAME_FORMAT = "juice-ice-adapter-%s-linux";
  private static final Pattern JUICE_LINUX_FILENAME_PATTERN = Pattern.compile("juice-ice-adapter-(.+)-linux");
  private static final String AOT_CACHE_FILENAME_FORMAT = "faf-ice-adapter-%s-client-%s-jvm-%s.aot";
  private static final String AOT_CACHE_FILE_EXTENSION = ".aot";
  private static final String AOT_TRAINING_FILE_EXTENSION = ".training";
  private static final String AOT_FILENAME_PREFIX = "faf-ice-adapter-";

  private final ClientProperties clientProperties;
  private final DataPrefs dataPrefs;
  private final OperatingSystem operatingSystem;
  private final TaskService taskService;
  private final WebClient defaultWebClient;
  private final ObjectFactory<DownloadIceAdapterTask> downloadIceAdapterTaskFactory;

  private record IceAdapterArtifactConfig(
      String latestVersionUrl,
      String releasesUrl,
      List<String> downloadUrlFormats,
      String filenameFormat,
      Pattern filenamePattern,
      boolean requiresExecutable
  ) {}

  public boolean isJuiceSupported() {
    return operatingSystem instanceof OsWindows || operatingSystem instanceof OsPosix;
  }

  public IceAdapterType getEffectiveIceAdapterType(IceAdapterType requestedType) {
    return requestedType == IceAdapterType.JUICE && isJuiceSupported()
        ? IceAdapterType.JUICE
        : IceAdapterType.JAVA;
  }

  private IceAdapterArtifactConfig getArtifactConfig(IceAdapterType type) {
    return switch (type) {
      case JAVA -> new IceAdapterArtifactConfig(
          clientProperties.getIceAdapter().getQueryLatestVersionUrl(),
          clientProperties.getIceAdapter().getQueryReleasesUrl(),
          clientProperties.getIceAdapter().getDownloadUrlFormats(),
          ICE_ADAPTER_JAR_FILENAME_FORMAT,
          ICE_ADAPTER_JAR_FILENAME_PATTERN,
          false
      );
      case JUICE -> {
        boolean posix = operatingSystem instanceof OsPosix;
        ClientProperties.JuiceIceAdapter juiceProperties = clientProperties.getJuiceIceAdapter();
        yield new IceAdapterArtifactConfig(
            juiceProperties.getQueryLatestVersionUrl(),
            juiceProperties.getQueryReleasesUrl(),
            posix ? juiceProperties.getLinuxDownloadUrlFormats() : juiceProperties.getWindowsDownloadUrlFormats(),
            posix ? JUICE_LINUX_FILENAME_FORMAT : JUICE_WINDOWS_FILENAME_FORMAT,
            posix ? JUICE_LINUX_FILENAME_PATTERN : JUICE_WINDOWS_FILENAME_PATTERN,
            posix
        );
      }
    };
  }

  /**
   * Resolves the artifact of the latest ICE adapter release for the given adapter type, downloading it if necessary.
   * If the latest version cannot be determined or downloaded (e.g. GitHub is unreachable or rate limited), falls back
   * to the newest locally available artifact.
   *
   * @param type which ICE adapter implementation to resolve
   * @param usePreRelease whether pre-releases should be considered when determining the latest version
   */
  @Cacheable(value = CacheNames.ICE_ADAPTER, sync = true)
  public Mono<Path> getNewestIceAdapter(IceAdapterType type, boolean usePreRelease) {
    IceAdapterType effectiveType = getEffectiveIceAdapterType(type);
    IceAdapterArtifactConfig config = getArtifactConfig(effectiveType);

    Mono<String> latestVersion = usePreRelease
        ? queryLatestVersionIncludingPreReleases(config.releasesUrl())
        : queryLatestVersion(config.latestVersionUrl());

    return latestVersion.flatMap(version -> {
      Path artifactPath = getIceAdapterPath(effectiveType, version);
      return downloadIceAdapterIfNecessary(effectiveType, version, artifactPath).thenReturn(artifactPath);
    }).onErrorResume(throwable -> findNewestLocalIceAdapter(effectiveType).map(artifactPath -> {
      log.warn("Could not get latest ICE adapter, falling back to `{}`", artifactPath, throwable);
      return Mono.just(artifactPath);
    }).orElseGet(() -> Mono.error(throwable)));
  }

  @Cacheable(value = CacheNames.ICE_ADAPTER, sync = true)
  public Mono<Path> getNewestIceAdapter(boolean usePreRelease) {
    return getNewestIceAdapter(IceAdapterType.JAVA, usePreRelease);
  }

  @VisibleForTesting
  Mono<String> queryLatestVersion() {
    return queryLatestVersion(clientProperties.getIceAdapter().getQueryLatestVersionUrl());
  }

  private Mono<String> queryLatestVersion(String url) {
    return defaultWebClient.get()
                           .uri(url)
                           .accept(MediaType.parseMediaType("application/vnd.github.v3+json"))
                           .retrieve()
                           .bodyToMono(GitHubRelease.class)
                           .map(GitHubRelease::getTagName)
                           .switchIfEmpty(Mono.error(new IllegalStateException("No ICE adapter release found")));
  }

  /**
   * Queries all releases (including pre-releases) and returns the highest version among them.
   */
  @VisibleForTesting
  Mono<String> queryLatestVersionIncludingPreReleases() {
    return queryLatestVersionIncludingPreReleases(clientProperties.getIceAdapter().getQueryReleasesUrl());
  }

  private Mono<String> queryLatestVersionIncludingPreReleases(String url) {
    return defaultWebClient.get()
                           .uri(url)
                           .accept(MediaType.parseMediaType("application/vnd.github.v3+json"))
                           .retrieve()
                           .bodyToFlux(GitHubRelease.class)
                           .map(GitHubRelease::getTagName)
                           .reduce((first, second) -> new ComparableVersion(first).compareTo(
                               new ComparableVersion(second)) >= 0 ? first : second)
                           .switchIfEmpty(Mono.error(new IllegalStateException("No ICE adapter release found")));
  }

  @VisibleForTesting
  Optional<Path> findNewestLocalIceAdapterJar() {
    return findNewestLocalIceAdapter(IceAdapterType.JAVA);
  }

  @VisibleForTesting
  Optional<Path> findNewestLocalIceAdapter(IceAdapterType type) {
    Path iceAdapterDirectory = dataPrefs.getIceAdapterDirectory();
    if (!Files.isDirectory(iceAdapterDirectory)) {
      return Optional.empty();
    }

    IceAdapterArtifactConfig config = getArtifactConfig(type);
    Pattern pattern = config.filenamePattern();
    boolean requireExecutable = config.requiresExecutable();
    try (Stream<Path> files = Files.list(iceAdapterDirectory)) {
      return files.filter(Files::isRegularFile)
                  .filter(file -> !requireExecutable || Files.isExecutable(file))
                  .filter(file -> pattern.matcher(file.getFileName().toString()).matches())
                  .max(Comparator.comparing(file -> getArtifactVersion(file, pattern)));
    } catch (IOException e) {
      log.warn("Could not list ICE adapter directory `{}`", iceAdapterDirectory, e);
      return Optional.empty();
    }
  }

  private static ComparableVersion getArtifactVersion(Path artifactPath, Pattern pattern) {
    Matcher matcher = pattern.matcher(artifactPath.getFileName().toString());
    return new ComparableVersion(matcher.matches() ? matcher.group(1) : "");
  }

  private static ComparableVersion getIceAdapterJarVersion(Path iceAdapterJar) {
    return getArtifactVersion(iceAdapterJar, ICE_ADAPTER_JAR_FILENAME_PATTERN);
  }

  @VisibleForTesting
  Path getIceAdapterJarPath(String version) {
    return getIceAdapterPath(IceAdapterType.JAVA, version);
  }

  @VisibleForTesting
  Path getIceAdapterPath(IceAdapterType type, String version) {
    return dataPrefs.getIceAdapterDirectory().resolve(String.format(getArtifactConfig(type).filenameFormat(), version));
  }

  /**
   * Returns the path of the AOT cache for the given ICE adapter jar. The cache is bound to the ICE adapter version, the
   * client version, as the client provides the JavaFX jars on the ICE adapter's classpath, and the JVM version, as the
   * ICE adapter runs on the client's JVM and a cache is only usable by the exact JVM that created it.
   */
  public Path getAotCachePath(Path iceAdapterJar) {
    String iceAdapterVersion = getIceAdapterJarVersion(iceAdapterJar).toString();
    String fileName = String.format(AOT_CACHE_FILENAME_FORMAT, iceAdapterVersion, Version.getCurrentVersion(),
                                    Runtime.version()).replaceAll("[^A-Za-z0-9._-]", "_");
    return iceAdapterJar.toAbsolutePath().resolveSibling(fileName);
  }

  /**
   * Returns a new, unique file for an ICE adapter run to record the given AOT cache to. Leftovers of earlier recordings
   * of the same cache, e.g. from a client that exited before its ICE adapter, are deleted first.
   */
  public Path newAotTrainingOutput(Path aotCache) throws IOException {
    Path iceAdapterDirectory = aotCache.toAbsolutePath().getParent();
    Files.createDirectories(iceAdapterDirectory);
    String trainingPrefix = aotCache.getFileName() + ".";
    deleteAotFiles(iceAdapterDirectory, fileName -> fileName.startsWith(trainingPrefix));
    return iceAdapterDirectory.resolve(trainingPrefix + UUID.randomUUID() + AOT_TRAINING_FILE_EXTENSION);
  }

  /**
   * Deletes all AOT caches and recordings in the ICE adapter directory other than those of the given cache, as caches
   * of other ICE adapter or client versions can never be used again.
   */
  public void deleteStaleAotCaches(Path currentAotCache) {
    String currentFileName = currentAotCache.getFileName().toString();
    deleteAotFiles(currentAotCache.toAbsolutePath().getParent(),
                   fileName -> fileName.startsWith(AOT_FILENAME_PREFIX) && fileName.contains(
                       AOT_CACHE_FILE_EXTENSION) && !fileName.startsWith(currentFileName));
  }

  private void deleteAotFiles(Path iceAdapterDirectory, Predicate<String> fileNameFilter) {
    if (!Files.isDirectory(iceAdapterDirectory)) {
      return;
    }

    try (Stream<Path> files = Files.list(iceAdapterDirectory)) {
      files.filter(Files::isRegularFile).filter(file -> fileNameFilter.test(file.getFileName().toString()))
           .forEach(file -> {
             try {
               Files.delete(file);
               log.info("Deleted ICE adapter AOT file `{}`", file);
             } catch (IOException e) {
               // Can happen on Windows while another ICE adapter still writes or uses the file
               log.warn("Could not delete ICE adapter AOT file `{}`", file, e);
             }
           });
    } catch (IOException e) {
      log.warn("Could not list ICE adapter directory `{}`", iceAdapterDirectory, e);
    }
  }

  @VisibleForTesting
  Mono<Void> downloadIceAdapterIfNecessary(String version, Path iceAdapterJar) {
    return downloadIceAdapterIfNecessary(IceAdapterType.JAVA, version, iceAdapterJar);
  }

  @VisibleForTesting
  Mono<Void> downloadIceAdapterIfNecessary(IceAdapterType type, String version, Path artifactPath) {
    IceAdapterArtifactConfig config = getArtifactConfig(type);
    boolean markExecutable = config.requiresExecutable();
    if (Files.exists(artifactPath)) {
      log.info("Found ICE adapter version: {}", version);
      if (markExecutable && !Files.isExecutable(artifactPath) && !artifactPath.toFile().setExecutable(true, false)) {
        return Mono.error(new IOException("Could not mark ICE adapter `" + artifactPath + "` as executable"));
      }
      return Mono.empty();
    }

    log.info("Downloading ICE adapter ({}) version: {}", type, version);
    DownloadIceAdapterTask downloadIceAdapterTask = downloadIceAdapterTaskFactory.getObject();
    downloadIceAdapterTask.setVersion(version);
    downloadIceAdapterTask.setTargetFile(artifactPath);
    downloadIceAdapterTask.setDownloadUrlFormats(config.downloadUrlFormats());
    downloadIceAdapterTask.setExecutable(markExecutable);
    return taskService.submitTask(downloadIceAdapterTask).getMono();
  }
}
