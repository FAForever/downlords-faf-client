package com.faforever.client.map.generator;

import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.os.OsPosix;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.test.PlatformTest;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

public class GenerateMapTaskTest extends PlatformTest {

  private static final String FIRST_MAP = "neroxis_map_generator_2.0.0_first";
  private static final String SECOND_MAP = "neroxis_map_generator_2.0.0_second";

  @TempDir
  private Path tempDirectory;

  private GenerateMapTask instance;

  @Mock
  private NotificationService notificationService;
  @Mock
  private I18n i18n;

  @BeforeEach
  public void setup() throws Exception {
    ForgedAlliancePrefs forgedAlliancePrefs = new ForgedAlliancePrefs();
    forgedAlliancePrefs.setVaultBaseDirectory(tempDirectory);
    Files.createDirectories(forgedAlliancePrefs.getMapsDirectory());

    instance = new GenerateMapTask(notificationService, i18n, new OsPosix(), forgedAlliancePrefs);
  }

  @Test
  public void testCallWithoutVersionThrowsException() throws Exception {
    assertEquals("Version hasn't been set.", assertThrows(NullPointerException.class, () -> instance.call()).getMessage());
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  public void testTimedOutGeneratorIsKilledAndCompletedMapsAreReturned() throws Exception {
    prepareHangingGenerator(FIRST_MAP, SECOND_MAP);
    instance.setGeneratorOptions(GeneratorOptions.builder().mapSize(512).spawnCount(2).numTeams(2).build());

    assertEquals(List.of(FIRST_MAP), instance.call());

    assertFalse(getGeneratorProcess().map(ProcessHandle::isAlive).orElse(false));
    verify(notificationService).addImmediateErrorNotification(any(), eq("game.mapGeneration.failed.message"));
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  public void testTimedOutGeneratorWithoutCompletedMapThrowsException() throws Exception {
    prepareHangingGenerator(FIRST_MAP);
    instance.setMapName(FIRST_MAP);

    RuntimeException exception = assertThrows(RuntimeException.class, () -> instance.call());

    assertInstanceOf(TimeoutException.class, exception.getCause());
    assertFalse(getGeneratorProcess().map(ProcessHandle::isAlive).orElse(false));
    verifyNoInteractions(notificationService);
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  public void testVisualizingGeneratorIsNotKilled() throws Exception {
    prepareHangingGenerator(FIRST_MAP);
    instance.setGeneratorOptions(GeneratorOptions.builder().commandLineArgs("--visualize").build());

    try {
      assertEquals(List.of(FIRST_MAP), instance.call());
      assertTrue(getGeneratorProcess().map(ProcessHandle::isAlive).orElse(false));
    } finally {
      getGeneratorProcess().ifPresent(ProcessHandle::destroyForcibly);
    }
    verifyNoInteractions(notificationService);
  }

  private void prepareHangingGenerator(String... mapNames) throws Exception {
    Path generator = tempDirectory.resolve("generator");
    Files.writeString(generator, """
        #!/bin/sh
        echo $$ > "%s"
        printf '%%s\\n' %s
        exec sleep 60
        """.formatted(getPidFile(), String.join(" ", mapNames)));
    assertTrue(generator.toFile().setExecutable(true));

    instance.setVersion(new ComparableVersion("2.0.0"));
    instance.setGeneratorExecutableFile(generator);
    instance.setTimeoutSeconds(2);
  }

  private Optional<ProcessHandle> getGeneratorProcess() throws Exception {
    return ProcessHandle.of(Long.parseLong(Files.readString(getPidFile()).strip()));
  }

  private Path getPidFile() {
    return tempDirectory.resolve("generator.pid");
  }
}
