package com.faforever.client.logging;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsPosix;
import com.faforever.client.player.PlayerService;
import com.faforever.client.test.ServiceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

public class LoggingServiceTest extends ServiceTest {

  private static final Pattern GAME_LOG_PATTERN = Pattern.compile("game((_\\d+)?_\\d*(_return\\d+)?)?.log");
  private static final Pattern REPLAY_LOG_PATTERN = Pattern.compile("replay((_\\d+)?_\\d*)?.log");

  @InjectMocks
  private LoggingService instance;
  @Spy
  private OperatingSystem operatingSystem = new OsPosix();
  @Mock
  private PlayerService playerService;
  @TempDir
  private Path logDirectory;


  @BeforeEach
  public void setUp() throws Exception {
    PlayerInfo playerInfo = new PlayerInfo();
    playerInfo.setId(1);
    when(playerService.getCurrentPlayer()).thenReturn(playerInfo);
    when(operatingSystem.getLoggingDirectory()).thenReturn(Path.of("."));
  }

  @Test
  public void testGetNewLogFile() throws Exception {
    assertTrue(GAME_LOG_PATTERN.matcher(instance.getNewGameLogFile(0).getFileName().toString()).matches());
  }

  @Test
  public void testGetNewReturnedGameLogFileKeepsTheCrashedGamesLogs() throws Exception {
    Path logFile = instance.getNewReturnedGameLogFile(7);

    assertEquals("game_1_7_return1.log", logFile.getFileName().toString());
    assertTrue(GAME_LOG_PATTERN.matcher(logFile.getFileName().toString()).matches());

    when(operatingSystem.getLoggingDirectory()).thenReturn(logDirectory);
    Files.createFile(instance.getNewReturnedGameLogFile(7));
    assertEquals("game_1_7_return2.log", instance.getNewReturnedGameLogFile(7).getFileName().toString());
  }

  @Test
  public void testGetNewReplayLogFile() throws Exception {
    assertTrue(REPLAY_LOG_PATTERN.matcher(instance.getNewReplayLogFile(0).getFileName().toString()).matches());
  }

  @Test
  public void testGetMostRecentLogFile() throws Exception {
    Files.createDirectories(operatingSystem.getLoggingDirectory());
    Files.write(instance.getNewGameLogFile(0), new byte[]{});
    Files.write(instance.getNewGameLogFile(1), new byte[]{});
    Thread.sleep(10);
    Files.write(instance.getNewGameLogFile(2), new byte[]{});
    assertEquals("game_1_2.log", instance.getMostRecentGameLogFile().get().getFileName().toString());

    Files.delete(instance.getNewGameLogFile(0));
    Files.delete(instance.getNewGameLogFile(1));
    Files.delete(instance.getNewGameLogFile(2));
  }
}
