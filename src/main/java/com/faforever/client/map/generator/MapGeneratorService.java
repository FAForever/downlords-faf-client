package com.faforever.client.map.generator;

import com.faforever.client.config.CacheNames;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.task.TaskService;
import com.faforever.client.update.GitHubRelease;
import com.faforever.client.util.Assert;
import com.google.common.annotations.VisibleForTesting;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.InvalidParameterException;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Lazy
@Service
@Slf4j
@RequiredArgsConstructor
public class MapGeneratorService implements DisposableBean {

  /**
   * Naming template for generated maps. It is all lower case because server expects lower case names for maps.
   */
  public static final String GENERATED_MAP_NAME = "neroxis_map_generator_%s_%s";
  public static final String GENERATOR_EXECUTABLE_FILENAME = "MapGenerator_%s.jar";
  public static final String NATIVE_GENERATOR_DIRECTORY_NAME = "neroxis-generator_%s";
  @VisibleForTesting
  public static final String GENERATOR_EXECUTABLE_SUB_DIRECTORY = "map_generator";
  public static final int GENERATION_TIMEOUT_SECONDS = 60 * 3;
  private static final Pattern VERSION_PATTERN = Pattern.compile("\\d\\d?\\d?\\.\\d\\d?\\d?\\.\\d\\d?\\d?");
  protected static final Pattern GENERATED_MAP_PATTERN = Pattern.compile("neroxis_map_generator_(" + VERSION_PATTERN + ")_(.*)");

  private final TaskService taskService;
  private final ClientProperties clientProperties;
  private final ForgedAlliancePrefs forgedAlliancePrefs;
  private final DataPrefs dataPrefs;
  @Lazy
  private final WebClient defaultWebClient;
  private final ObjectFactory<GenerateMapTask> generateMapTaskFactory;
  private final ObjectFactory<DownloadMapGeneratorTask> downloadMapGeneratorTaskFactory;
  private final ObjectFactory<GeneratorOptionsTask> generatorOptionsTaskFactory;
  private final OperatingSystem operatingSystem;

  private ComparableVersion defaultGeneratorVersion;

  @Override
  public void destroy() throws Exception {
    deleteGeneratedMaps();
  }

  private void deleteGeneratedMaps() {
    log.info("Deleting generated maps");
    Path customMapsDirectory = forgedAlliancePrefs.getMapsDirectory();
    if (customMapsDirectory != null && customMapsDirectory.toFile().exists()) {
      try (Stream<Path> listOfMapFiles = Files.list(customMapsDirectory)) {
        listOfMapFiles.filter(Files::isDirectory)
            .filter(mapPath -> GENERATED_MAP_PATTERN.matcher(mapPath.getFileName().toString()).matches())
            .forEach(generatedMapPath -> {
              try {
                FileSystemUtils.deleteRecursively(generatedMapPath);
              } catch (IOException e) {
                log.warn("Could not delete generated map directory {}", generatedMapPath, e);
              }
            });
      } catch (IOException e) {
        log.error("Could not list custom maps directory for deleting leftover generated maps.", e);
      } catch (RuntimeException e) {
        log.error("Could not delete generated map folder");
      }
    }
  }

  @VisibleForTesting
  private Mono<ComparableVersion> queryMaxSupportedVersion() {
    ComparableVersion minVersion = new ComparableVersion(String.valueOf(clientProperties.getMapGenerator()
        .getMinSupportedMajorVersion()));
    ComparableVersion maxVersion = new ComparableVersion(String.valueOf(clientProperties.getMapGenerator()
        .getMaxSupportedMajorVersion() + 1));

    return defaultWebClient.get()
        .uri(clientProperties.getMapGenerator().getQueryVersionsUrl())
        .accept(MediaType.parseMediaType("application/vnd.github.v3+json"))
        .retrieve()
        .bodyToFlux(GitHubRelease.class)
        .map(release -> new ComparableVersion(release.getTagName()))
        .filter(version -> version.compareTo(maxVersion) < 0 && minVersion.compareTo(version) < 0)
        .sort(Comparator.naturalOrder())
                           .last()
                           .switchIfEmpty(Mono.error(new RuntimeException("No valid generator version found")));
  }

  public Mono<List<String>> generateMap(String mapName) {
    Matcher matcher = GENERATED_MAP_PATTERN.matcher(mapName);
    if (!matcher.find()) {
      return Mono.error(new InvalidParameterException("Map name is not a generated map"));
    }

    ComparableVersion version = new ComparableVersion(matcher.group(1));
    String seed = matcher.group(2);

    Mono<Void> downloadGeneratorFuture = downloadGeneratorIfNecessary(version);

    GenerateMapTask generateMapTask = generateMapTaskFactory.getObject();
    generateMapTask.setVersion(version);
    generateMapTask.setMapName(mapName);

    return downloadGeneratorFuture.then(Mono.defer(() -> {
      generateMapTask.setGeneratorExecutableFile(getGeneratorExecutablePath(version));
      generateMapTask.setGeneratorWorkingDirectory(getGeneratorWorkingDirectory(version).orElse(null));
      return taskService.submitTask(generateMapTask).getMono();
    }));
  }

  public Mono<List<String>> generateMap(GeneratorOptions generatorOptions) {
    ComparableVersion version = defaultGeneratorVersion;
    Mono<Void> downloadGeneratorFuture = downloadGeneratorIfNecessary(version);

    GenerateMapTask generateMapTask = generateMapTaskFactory.getObject();
    generateMapTask.setVersion(version);
    generateMapTask.setGeneratorOptions(generatorOptions);

    return downloadGeneratorFuture.then(Mono.defer(() -> {
      generateMapTask.setGeneratorExecutableFile(getGeneratorExecutablePath(version));
      generateMapTask.setGeneratorWorkingDirectory(getGeneratorWorkingDirectory(version).orElse(null));
      return taskService.submitTask(generateMapTask).getMono();
    }));
  }

  public Mono<Void> downloadGeneratorIfNecessary(ComparableVersion version) {
    ComparableVersion minVersion = new ComparableVersion(String.valueOf(clientProperties.getMapGenerator()
        .getMinSupportedMajorVersion()));
    ComparableVersion maxVersion = new ComparableVersion(String.valueOf(clientProperties.getMapGenerator()
        .getMaxSupportedMajorVersion() + 1));
    if (version.compareTo(maxVersion) >= 0) {
      return Mono.error(new UnsupportedVersionException("New version not supported"));
    }
    if (version.compareTo(minVersion) < 0) {
      return Mono.error(new OutdatedVersionException("Old Version not supported"));
    }
    Path generatorExecutablePath = getGeneratorExecutablePath(version);

    if (!Files.exists(generatorExecutablePath)) {
      if (!VERSION_PATTERN.matcher(version.toString()).matches()) {
        log.warn("Unsupported generator version: {}", version);
        return Mono.error(new UnsupportedVersionException("Unsupported generator version: " + version));
      }

      log.info("Downloading MapGenerator version: {}", version);
      DownloadMapGeneratorTask downloadMapGeneratorTask = downloadMapGeneratorTaskFactory.getObject();
      downloadMapGeneratorTask.setVersion(version);
      return taskService.submitTask(downloadMapGeneratorTask).getMono();
    } else {
      log.info("Found MapGenerator version: {}", version);
      return Mono.empty();
    }
  }

  @Cacheable(value = CacheNames.MAP_GENERATOR, sync = true)
  public Mono<Void> getNewestGenerator() {
    return queryMaxSupportedVersion().doOnNext(newVersion -> defaultGeneratorVersion = newVersion)
                                     .flatMap(this::downloadGeneratorIfNecessary);
  }

  private Mono<List<String>> queryGeneratorOptions(String query) {
    Assert.checkNullIllegalState(defaultGeneratorVersion, "Generator version not set");
    GeneratorOptionsTask generatorOptionsTask = generatorOptionsTaskFactory.getObject();
    generatorOptionsTask.setVersion(defaultGeneratorVersion);
    generatorOptionsTask.setQuery(query);
    generatorOptionsTask.setGeneratorExecutableFile(getGeneratorExecutablePath(defaultGeneratorVersion));
    generatorOptionsTask.setGeneratorWorkingDirectory(
        getGeneratorWorkingDirectory(defaultGeneratorVersion).orElse(null));
    return taskService.submitTask(generatorOptionsTask).getMono();
  }

  public Mono<List<String>> getGeneratorSymmetries() {
    return queryGeneratorOptions("--symmetries");
  }

  public Mono<List<String>> getGeneratorStyles() {
    return queryGeneratorOptions("--styles");
  }

  public Mono<List<String>> getGeneratorTerrainStyles() {
    return queryGeneratorOptions("--terrain-styles");
  }

  public Mono<List<String>> getGeneratorTextureStyles() {
    return queryGeneratorOptions("--texture-styles");
  }

  public Mono<List<String>> getGeneratorResourceStyles() {
    return queryGeneratorOptions("--resource-styles");
  }

  public Mono<List<String>> getGeneratorPropStyles() {
    return queryGeneratorOptions("--prop-styles");
  }

  /**
   * Returns the path of the generator to execute for the given version. This is the launcher of the standalone build if
   * it has been installed for this platform, otherwise the jar.
   */
  @NotNull
  public Path getGeneratorExecutablePath(ComparableVersion version) {
    return getNativeGeneratorLauncherPath(version).filter(Files::exists).orElseGet(() -> getGeneratorJarPath(version));
  }

  @NotNull
  public Path getGeneratorJarPath(ComparableVersion version) {
    return dataPrefs.getMapGeneratorDirectory().resolve(String.format(GENERATOR_EXECUTABLE_FILENAME, version));
  }

  /**
   * Directory into which the standalone build of the given version is extracted.
   */
  @NotNull
  public Path getNativeGeneratorDirectory(ComparableVersion version) {
    return dataPrefs.getMapGeneratorDirectory().resolve(String.format(NATIVE_GENERATOR_DIRECTORY_NAME, version));
  }

  private Optional<Path> getNativeGeneratorLauncherPath(ComparableVersion version) {
    return getNativeGeneratorPlatform().map(
        platform -> getNativeGeneratorDirectory(version).resolve(platform.getLauncherPath()));
  }

  /**
   * Returns the application directory of the standalone build if it is installed for the given version. The standalone
   * generator has to be run from this directory, as its launcher configuration references the bundled runtime relative
   * to it. The jar has no specific working directory.
   */
  public Optional<Path> getGeneratorWorkingDirectory(ComparableVersion version) {
    Path nativeGeneratorDirectory = getNativeGeneratorDirectory(version);
    return getNativeGeneratorPlatform().filter(
                                           platform -> Files.exists(nativeGeneratorDirectory.resolve(platform.getLauncherPath())))
                                       .map(platform -> nativeGeneratorDirectory.resolve(
                                           platform.getApplicationDirectory()));
  }

  Optional<NativeGeneratorPlatform> getNativeGeneratorPlatform() {
    return NativeGeneratorPlatform.of(operatingSystem, System.getProperty("os.arch"));
  }

  public boolean isGeneratedMap(String mapName) {
    return GENERATED_MAP_PATTERN.matcher(mapName).matches();
  }

  /**
   * Generates multiple maps using GenerateMapTask.
   * This method properly handles multiple map generation and extracts all generated map names from the generator log.
   * Uses only the first seed, as the generator handles all seeds internally via --num-to-generate.
   * 
   * @param baseOptions the base options for map generation (same for all maps)
   * @param mapCount the number of maps to generate
   * @param seed the seed to use (only first seed, generator handles all seeds internally)
   * @return Mono emitting a list of MapGenerationResult objects
   */
  public Mono<List<MapGenerationResult>> generateMultipleMapsWithResults(
      GeneratorOptions baseOptions, 
      int mapCount, Long seed
  ) {
    if (baseOptions == null) {
      return Mono.error(new IllegalStateException("baseOptions must not be null"));
    }
    if (mapCount <= 0) {
      return Mono.error(new IllegalArgumentException("mapCount must be positive"));
    }

    log.debug("Starting multiple map generation with results: {} maps with seed {}", mapCount, seed);

    ComparableVersion version = defaultGeneratorVersion;
    GenerateMapTask task = generateMapTaskFactory.getObject();
    task.setVersion(version);
    task.setGeneratorOptions(baseOptions);
    task.setMapCount(mapCount);
    task.setSeed(seed);

    return downloadGeneratorIfNecessary(version).then(Mono.defer(() -> {
      task.setGeneratorExecutableFile(getGeneratorExecutablePath(version));
      task.setGeneratorWorkingDirectory(getGeneratorWorkingDirectory(version).orElse(null));
      return taskService.submitTask(task).getMono();
    })).map(mapNames -> mapNames.stream().map(mapName -> {
      Path mapDirectory = forgedAlliancePrefs.getMapsDirectory().resolve(mapName);
      return new MapGenerationResult(mapName, baseOptions, mapDirectory, Optional.empty());
    }).collect(java.util.stream.Collectors.toList()));
  }

}
