package com.faforever.client.replay;

import com.faforever.client.builders.GameInfoBuilder;
import com.faforever.client.game.GameService;
import com.faforever.client.player.PlayerService;
import com.faforever.client.remote.HmacAccess;
import com.faforever.client.test.ServiceTest;
import com.faforever.client.user.LoginService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ReplayServerTest extends ServiceTest {

  private static final int GAME_ID = 7;
  private static final int WAIT_MILLIS = 30_000;

  @Mock
  private LoginService loginService;
  @Mock
  private ReplayFileWriter replayFileWriter;
  @Mock
  private PlayerService playerService;
  @Mock
  private GameService gameService;

  private final List<Integer> writtenSizes = new CopyOnWriteArrayList<>();
  /** A replay of 100 bytes is written once this is open. */
  private volatile CountDownLatch smallWrite = new CountDownLatch(0);
  private final AtomicInteger remoteOpened = new AtomicInteger();
  private final AtomicInteger remoteClosed = new AtomicInteger();
  private DisposableServer remoteServer;
  private ReplayServer instance;
  private int port;

  @BeforeEach
  public void setUp() throws Exception {
    remoteServer = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes.ws("/", (inbound, _) -> {
      remoteOpened.incrementAndGet();
      return inbound.receive().then().doFinally(_ -> remoteClosed.incrementAndGet());
    })).bindNow();
    WebClient webClient = mock(WebClient.class, RETURNS_DEEP_STUBS);
    when(webClient.get().uri("/replay/access").retrieve().bodyToMono(HmacAccess.class)).thenReturn(
        Mono.just(new HmacAccess("ws://127.0.0.1:" + remoteServer.port() + "/")));
    when(gameService.getByUid(GAME_ID)).thenReturn(
        Optional.of(GameInfoBuilder.create().defaultValues().id(GAME_ID).get()));
    doAnswer(invocation -> {
      int size = invocation.<ByteArrayOutputStream>getArgument(0).size();
      if (size == 100) {
        smallWrite.await(WAIT_MILLIS, TimeUnit.MILLISECONDS);
      }
      return writtenSizes.add(size);
    }).when(replayFileWriter).writeReplayDataToFile(any(), any());

    instance = new ReplayServer(loginService, replayFileWriter, playerService, gameService, () -> webClient);
    port = instance.start(GAME_ID).get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
  }

  @AfterEach
  public void tearDown() {
    instance.stop();
    remoteServer.disposeNow();
  }

  private Socket startGame(int replaySize) throws Exception {
    int opened = remoteOpened.get();
    Socket game = new Socket(InetAddress.getByName("127.0.0.1"), port);
    game.getOutputStream().write(new byte[replaySize]);
    awaitCount(opened + 1, remoteOpened);
    return game;
  }

  private void awaitCount(int expected, AtomicInteger count) throws InterruptedException {
    long end = System.currentTimeMillis() + WAIT_MILLIS;
    while (count.get() < expected && System.currentTimeMillis() < end) {
      Thread.sleep(10);
    }
    assertEquals(expected, count.get());
  }

  @Test
  public void theWholeReplayOfAReturnedGameReplacesTheCrashedOnes() throws Exception {
    startGame(100).close();
    verify(replayFileWriter, timeout(WAIT_MILLIS)).writeReplayDataToFile(any(), any());

    Socket returnedGame = startGame(300);
    awaitCount(1, remoteClosed);
    returnedGame.close();

    verify(replayFileWriter, timeout(WAIT_MILLIS).times(2)).writeReplayDataToFile(any(), any());
    assertEquals(List.of(100, 300), writtenSizes);
  }

  @Test
  public void aReplayThatCouldNotBeWrittenIsNotTheLongerOne() throws Exception {
    startGame(100).close();
    verify(replayFileWriter, timeout(WAIT_MILLIS)).writeReplayDataToFile(any(), any());
    doThrow(new IOException("disk full")).doAnswer(
                                             invocation -> writtenSizes.add(invocation.<ByteArrayOutputStream>getArgument(0).size()))
                                         .when(replayFileWriter)
                                         .writeReplayDataToFile(any(), any());
    startGame(300).close();
    verify(replayFileWriter, timeout(WAIT_MILLIS).times(2)).writeReplayDataToFile(any(), any());

    startGame(200).close();

    verify(replayFileWriter, timeout(WAIT_MILLIS).times(3)).writeReplayDataToFile(any(), any());
    assertEquals(List.of(100, 200), writtenSizes);
  }

  @Test
  public void aReplayStillBeingWrittenDoesNotReplaceTheLongerOne() throws Exception {
    smallWrite = new CountDownLatch(1);
    startGame(100).close();
    verify(replayFileWriter, timeout(WAIT_MILLIS)).writeReplayDataToFile(any(), any());

    startGame(300).close();
    verify(replayFileWriter, after(500).times(1)).writeReplayDataToFile(any(), any());
    smallWrite.countDown();

    awaitWritten(2);
    assertEquals(List.of(100, 300), writtenSizes);
  }

  private void awaitWritten(int count) throws InterruptedException {
    long end = System.currentTimeMillis() + WAIT_MILLIS;
    while (writtenSizes.size() < count && System.currentTimeMillis() < end) {
      Thread.sleep(10);
    }
  }

  @Test
  public void aGameThatWasNotLetBackInKeepsTheCrashedOnesReplay() throws Exception {
    startGame(100).close();
    verify(replayFileWriter, timeout(WAIT_MILLIS)).writeReplayDataToFile(any(), any());

    startGame(10).close();

    verify(replayFileWriter, after(1000).times(1)).writeReplayDataToFile(any(), any());
    assertEquals(List.of(100), writtenSizes);
  }
}
