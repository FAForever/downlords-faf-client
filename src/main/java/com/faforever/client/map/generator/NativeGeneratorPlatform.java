package com.faforever.client.map.generator;

import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsMac;
import com.faforever.client.os.OsPosix;
import com.faforever.client.os.OsWindows;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.maven.artifact.versioning.ComparableVersion;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Platforms for which the map generator publishes a standalone (jpackage) build as a release asset. The asset names do
 * not contain the architecture, so each entry also records the architecture the archive is built for.
 */
@Getter
@RequiredArgsConstructor
enum NativeGeneratorPlatform {
  WINDOWS_X64(OsWindows.class, "windows", Set.of("amd64", "x86_64"), ".zip", Path.of("neroxis-generator.exe"),
              Path.of("")),
  LINUX_X64(OsPosix.class, "linux", Set.of("amd64", "x86_64"), ".tar.gz", Path.of("bin", "neroxis-generator"),
            Path.of("lib")),
  MACOS_ARM64(OsMac.class, "macos", Set.of("aarch64", "arm64"), ".tar.gz",
              Path.of("Contents", "MacOS", "neroxis-generator"), Path.of("Contents"));

  private static final String ASSET_NAME_FORMAT = "neroxis-generator-%s-%s%s";

  private final Class<? extends OperatingSystem> operatingSystemType;
  private final String assetOsName;
  private final Set<String> architectures;
  private final String archiveExtension;
  /**
   * Path of the launcher relative to the root of the extracted archive.
   */
  private final Path launcherPath;
  /**
   * Path of the application directory (containing the bundled runtime) relative to the root of the extracted archive.
   * The generator is run from this directory, as the launcher configuration references the runtime relative to it.
   */
  private final Path applicationDirectory;

  static Optional<NativeGeneratorPlatform> of(OperatingSystem operatingSystem, String architecture) {
    if (operatingSystem == null || architecture == null) {
      return Optional.empty();
    }
    String normalizedArchitecture = architecture.toLowerCase(Locale.ROOT);
    return Arrays.stream(values())
                 .filter(platform -> platform.operatingSystemType.isInstance(operatingSystem))
                 .filter(platform -> platform.architectures.contains(normalizedArchitecture))
                 .findFirst();
  }

  String getAssetName(ComparableVersion version) {
    return String.format(ASSET_NAME_FORMAT, assetOsName, version, archiveExtension);
  }

  boolean isZip() {
    return ".zip".equals(archiveExtension);
  }
}
