package com.faforever.client.map.generator;

import com.faforever.client.os.OsMac;
import com.faforever.client.os.OsPosix;
import com.faforever.client.os.OsUnknown;
import com.faforever.client.os.OsWindows;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class NativeGeneratorPlatformTest {

  @Test
  public void testSupportedPlatforms() {
    assertEquals(Optional.of(NativeGeneratorPlatform.WINDOWS_X64),
                 NativeGeneratorPlatform.of(new OsWindows(), "amd64"));
    assertEquals(Optional.of(NativeGeneratorPlatform.LINUX_X64), NativeGeneratorPlatform.of(new OsPosix(), "amd64"));
    assertEquals(Optional.of(NativeGeneratorPlatform.MACOS_ARM64), NativeGeneratorPlatform.of(new OsMac(), "aarch64"));
  }

  @Test
  public void testUnsupportedArchitectures() {
    assertEquals(Optional.empty(), NativeGeneratorPlatform.of(new OsWindows(), "aarch64"));
    assertEquals(Optional.empty(), NativeGeneratorPlatform.of(new OsPosix(), "aarch64"));
    assertEquals(Optional.empty(), NativeGeneratorPlatform.of(new OsMac(), "x86_64"));
    assertEquals(Optional.empty(), NativeGeneratorPlatform.of(new OsUnknown(), "amd64"));
    assertEquals(Optional.empty(), NativeGeneratorPlatform.of(null, "amd64"));
  }

  @Test
  public void testAssetNames() {
    ComparableVersion version = new ComparableVersion("1.23.0");
    assertEquals("neroxis-generator-windows-1.23.0.zip", NativeGeneratorPlatform.WINDOWS_X64.getAssetName(version));
    assertEquals("neroxis-generator-linux-1.23.0.tar.gz", NativeGeneratorPlatform.LINUX_X64.getAssetName(version));
    assertEquals("neroxis-generator-macos-1.23.0.tar.gz", NativeGeneratorPlatform.MACOS_ARM64.getAssetName(version));
  }
}
