package com.faforever.client.map.generator;

import lombok.Builder;
import org.apache.maven.artifact.versioning.ComparableVersion;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Builder
public record GeneratorCommand(
    Path javaExecutable,
    Path generatorExecutableFile, Path outputFolder,
    ComparableVersion version,
    String mapName,
    GeneratorOptions generatorOptions,
    Integer spawnCount,
    Integer numTeams,
    Integer mapSize,
    String seed,
    Integer numToGenerate,
    GenerationType generationType,
    String symmetry,
    String style,
    String terrainStyle,
    String textureStyle,
    String resourceStyle,
    String propStyle,
    Float reclaimDensity,
    Float resourceDensity,
    String commandLineArgs
) {

  public List<String> getCommand() {
    if (generatorExecutableFile == null) {
      throw new IllegalStateException("Map generator path not set");
    }
    List<String> command = new ArrayList<>(getLaunchCommand());
    if (version.compareTo(new ComparableVersion("1")) >= 0) {
      if (outputFolder != null && !specifiesOutputFolder(commandLineArgs)) {
        command.addAll(Arrays.asList("--folder-path", outputFolder.toAbsolutePath().toString()));
      }

      if (commandLineArgs != null) {
        command.addAll(Arrays.asList(commandLineArgs.split(" ")));
        return command;
      }

      if (mapName != null) {
        command.addAll(Arrays.asList("--map-name", mapName));
        return command;
      }

      if (mapSize == null || spawnCount == null || numTeams == null) {
        throw new IllegalStateException("Map generation parameters not properly set");
      }

      command.addAll(
          Arrays.asList("--map-size", mapSize.toString(), "--spawn-count", spawnCount.toString(), "--num-teams",
                        numTeams.toString()));

      if (numToGenerate != null && numToGenerate > 1) {
        command.addAll(Arrays.asList("--num-to-generate", String.valueOf(numToGenerate)));
      }

      if (generationType != null && generationType != GenerationType.CASUAL) {
        switch (generationType) {
          case BLIND -> command.add("--blind");
          case TOURNAMENT -> command.add("--tournament-style");
          case UNEXPLORED -> command.add("--unexplored");
        }
        return command;
      }

      if (seed != null) {
        command.addAll(Arrays.asList("--seed", seed));
      }

      if (symmetry != null) {
        command.addAll(Arrays.asList("--terrain-symmetry", symmetry));
      }

      if (style != null) {
        command.addAll(Arrays.asList("--style", style));
        return command;
      }

      if (terrainStyle != null) {
        command.addAll(Arrays.asList("--terrain-style", terrainStyle));
      }

      if (textureStyle != null) {
        command.addAll(Arrays.asList("--texture-style", textureStyle));
      }

      if (resourceStyle != null) {
        command.addAll(Arrays.asList("--resource-style", resourceStyle));
      }

      if (propStyle != null) {
        command.addAll(Arrays.asList("--prop-style", propStyle));
      }

      if (resourceDensity != null) {
        command.addAll(Arrays.asList("--resource-density", String.valueOf(resourceDensity)));
      }

      if (reclaimDensity != null) {
        command.addAll(Arrays.asList("--reclaim-density", String.valueOf(reclaimDensity)));
      }

      return command;
    } else {
      command.addAll(Arrays.asList(".", String.valueOf(seed), version.toString(), mapName));
      return command;
    }
  }

  /**
   * The standalone generator builds are launched directly, the jar requires a java executable.
   */
  private List<String> getLaunchCommand() {
    String generatorPath = generatorExecutableFile.toAbsolutePath().toString();
    if (!isJar()) {
      return List.of(generatorPath);
    }
    if (javaExecutable == null) {
      throw new IllegalStateException("Java executable not set");
    }
    return List.of(javaExecutable.toAbsolutePath().toString(), "-jar", generatorPath);
  }

  private static boolean specifiesOutputFolder(String commandLineArgs) {
    return commandLineArgs != null && (commandLineArgs.contains("--folder-path") || commandLineArgs.contains(
        "--out-path"));
  }

  private boolean isJar() {
    return generatorExecutableFile.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
  }
}
