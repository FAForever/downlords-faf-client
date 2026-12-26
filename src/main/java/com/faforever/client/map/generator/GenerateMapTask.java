package com.faforever.client.map.generator;

import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsUtils;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.task.CompletableTask;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;

@Slf4j
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@Setter
public class GenerateMapTask extends CompletableTask<List<String>> {
  private static final Logger generatorLogger = LoggerFactory.getLogger("faf-map-generator");

  private final NotificationService notificationService;
  private final I18n i18n;
  private final OperatingSystem operatingSystem;
  private final ForgedAlliancePrefs forgedAlliancePrefs;

  private Path generatorExecutableFile;
  /**
   * Directory to run the generator from. If set, the maps directory is passed as output folder instead.
   */
  private Path generatorWorkingDirectory;
  private ComparableVersion version;
  private GeneratorOptions generatorOptions;
  private String mapName;
  private int mapCount;
  private Long seed;
  private long timeoutSeconds = MapGeneratorService.GENERATION_TIMEOUT_SECONDS;

  @Autowired
  public GenerateMapTask(NotificationService notificationService, I18n i18n, OperatingSystem operatingSystem,
                         ForgedAlliancePrefs forgedAlliancePrefs) {
    super(Priority.HIGH);
    this.forgedAlliancePrefs = forgedAlliancePrefs;
    this.notificationService = notificationService;
    this.i18n = i18n;
    this.operatingSystem = operatingSystem;
  }

  @Override
  protected List<String> call() throws Exception {
    Objects.requireNonNull(version, "Version hasn't been set.");

    updateTitle(i18n.get("game.mapGeneration.generateMap.title", version));

    GeneratorCommand.GeneratorCommandBuilder generatorCommandBuilder = GeneratorCommand.builder()
                                                                                       .version(version)
                                                                                       .generatorExecutableFile(
                                                                                           generatorExecutableFile)
                                                                                       .javaExecutable(
                                                                                           operatingSystem.getJavaExecutablePath())
                                                                                       .mapName(mapName)
                                                                                       .numToGenerate(mapCount)
                                                                                       .seed(
                                                                                           seed != null ? seed.toString() : null);

    if (generatorOptions != null) {
      generatorCommandBuilder.spawnCount(generatorOptions.spawnCount())
                             .numTeams(generatorOptions.numTeams())
                             .mapSize(generatorOptions.mapSize())
                             .seed(generatorOptions.seed())
                             .generationType(generatorOptions.generationType())
                             .symmetry(generatorOptions.symmetry())
                             .style(generatorOptions.style())
                             .terrainStyle(generatorOptions.terrainStyle())
                             .textureStyle(generatorOptions.textureStyle())
                             .resourceStyle(generatorOptions.resourceStyle())
                             .propStyle(generatorOptions.propStyle())
                             .resourceDensity(generatorOptions.resourceDensity())
                             .reclaimDensity(generatorOptions.reclaimDensity())
                             .commandLineArgs(generatorOptions.commandLineArgs());
    }

    Path mapsDirectory = forgedAlliancePrefs.getMapsDirectory();
    Path workingDirectory = mapsDirectory;
    if (generatorWorkingDirectory != null) {
      workingDirectory = generatorWorkingDirectory;
      generatorCommandBuilder.outputFolder(mapsDirectory);
    }

    try {
      List<String> command = generatorCommandBuilder.build().getCommand();

      ProcessBuilder processBuilder = new ProcessBuilder();
      processBuilder.directory(workingDirectory.toFile());
      processBuilder.command(command);

      log.info("Starting map generator in directory: `{}` with command: `{}`", processBuilder.directory(),
               String.join(" ", processBuilder.command()));

      Process process = processBuilder.start();
      Set<String> generatedMapNames = Collections.synchronizedSet(new LinkedHashSet<>());
      OsUtils.gobbleLines(process.getInputStream(), msg -> {
        generatorLogger.info(msg);
        Matcher matcher = MapGeneratorService.GENERATED_MAP_PATTERN.matcher(msg);
        if (matcher.find()) {
          generatedMapNames.add(matcher.group());
        }
      });
      OsUtils.gobbleLines(process.getErrorStream(), generatorLogger::error);
      boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
      List<String> mapNames = List.copyOf(generatedMapNames);
      if (!finished && !isVisualize()) {
        log.warn("Map generation timed out, killing process");
        process.destroyForcibly().waitFor();
        // The generator prints the name of a map before it generates it, so the last map is not complete
        if (mapNames.size() <= 1) {
          throw new TimeoutException("Map generation timed out");
        }
        mapNames = mapNames.subList(0, mapNames.size() - 1);
        notificationService.addImmediateErrorNotification(new RuntimeException("Map generation timed out"),
                                                          "game.mapGeneration.failed.message");
      }

      log.info("Successfully generated {} map(s): {}", mapNames.size(), mapNames);
      return mapNames;
    } catch (Exception e) {
      log.error("Could not start map generator", e);
      throw new RuntimeException(e);
    }
  }

  private boolean isVisualize() {
    return generatorOptions != null && generatorOptions.commandLineArgs() != null && generatorOptions.commandLineArgs()
                                                                                                     .contains(
                                                                                                         "--visualize");
  }
}
