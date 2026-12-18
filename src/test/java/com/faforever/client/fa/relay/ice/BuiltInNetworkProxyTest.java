package com.faforever.client.fa.relay.ice;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.player.PlayerService;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.MessageTarget;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// A hang fails the test with its stack instead of holding the build until the CI limit.
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class BuiltInNetworkProxyTest extends ServiceTest {

  private static final int WAIT_MILLIS = 5000;

  @Mock
  private PlayerService playerService;
  @Mock
  private IceAdapterCallbacks callbacks;

  private BuiltInNetworkProxy instance;
  private Socket game;
  private DataInputStream fromClient;

  @BeforeEach
  public void setUp() throws Exception {
    PlayerInfo player = mock(PlayerInfo.class);
    lenient().when(player.getUsername()).thenReturn("junit");
    lenient().when(player.getId()).thenReturn(5);
    lenient().when(playerService.getCurrentPlayer()).thenReturn(player);

    instance = new BuiltInNetworkProxy(playerService, new ObjectMapper());
    instance.setLobbyInitMode("auto");

    int port = instance.start(2000, false, callbacks).get();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
  }

  @AfterEach
  public void tearDown() throws IOException {
    instance.quit();
    game.close();
  }

  private void sendFromGame(String command, Object... args) throws IOException {
    game.getOutputStream().write(frame(command, args));
    game.getOutputStream().flush();
  }

  private static byte[] frame(String command, Object... args) {
    ByteBuffer buffer = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
    byte[] name = command.getBytes(StandardCharsets.UTF_8);
    buffer.putInt(name.length).put(name).putInt(args.length);
    for (Object arg : args) {
      if (arg instanceof Integer number) {
        buffer.put((byte) 0).putInt(number);
      } else {
        byte[] text = String.valueOf(arg).getBytes(StandardCharsets.UTF_8);
        buffer.put((byte) 1).putInt(text.length).put(text);
      }
    }
    byte[] bytes = new byte[buffer.position()];
    buffer.flip().get(bytes);
    return bytes;
  }

  private static int readInt(DataInputStream in) throws IOException {
    return Integer.reverseBytes(in.readInt());
  }

  private static String readString(DataInputStream in) throws IOException {
    byte[] bytes = new byte[readInt(in)];
    in.readFully(bytes);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static List<Object> readMessage(Socket socket, DataInputStream in) throws IOException {
    socket.setSoTimeout(WAIT_MILLIS);
    List<Object> message = new ArrayList<>();
    message.add(readString(in));
    int argCount = readInt(in);
    for (int i = 0; i < argCount; i++) {
      message.add(in.readByte() == 0 ? (Object) readInt(in) : readString(in));
    }
    return message;
  }

  private List<Object> readMessage() throws IOException {
    return readMessage(game, fromClient);
  }

  /** The game is connected once the client has passed one of its messages on. */
  private void gameConnected() throws Exception {
    sendFromGame("GameState", "Lobby");
    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived(eq("GameState"), any());
  }

  private static List<Map<String, Object>> iceServers(CoturnServer server) {
    return Mappers.getMapper(IceServerMapper.class).map(List.of(server));
  }

  @Test
  public void testIdleGetsIceServersThenCreateLobby() throws Exception {
    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals(List.of("CreateLobby", 1, 0, "junit", 5, 1), readMessage());
  }

  @Test
  public void testGameMessagesGoToTheCallbacksUnchanged() throws Exception {
    sendFromGame("IceMsg", 7, "{\"a\":1}");

    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived("IceMsg", List.of(7, "{\"a\":1}"));
  }

  @Test
  public void testMessagesCutAnywhereInTheStreamArriveWhole() throws Exception {
    byte[] first = frame("IceMsg", 7, "{\"a\":1}");
    byte[] second = frame("GameState", "Lobby");
    byte[] stream = new byte[first.length + second.length];
    System.arraycopy(first, 0, stream, 0, first.length);
    System.arraycopy(second, 0, stream, first.length, second.length);
    int cut = first.length + 6;
    game.getOutputStream().write(stream, 0, cut);
    game.getOutputStream().flush();
    Thread.sleep(200);
    game.getOutputStream().write(stream, cut, stream.length - cut);
    game.getOutputStream().flush();

    ArgumentCaptor<String> commands = ArgumentCaptor.forClass(String.class);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
    verify(callbacks, timeout(WAIT_MILLIS).times(2)).onGpgNetMessageReceived(commands.capture(), args.capture());
    assertEquals(List.of("IceMsg", "GameState"), commands.getAllValues());
    assertEquals(List.of(List.of(7, "{\"a\":1}"), List.of("Lobby")), args.getAllValues());
  }

  @Test
  public void testConnectToPeerSendsOfferAsInt() throws Exception {
    gameConnected();

    instance.connectToPeer("other", 9, true);

    assertEquals(List.of("ConnectToPeer", "other", 9, 1), readMessage());
  }

  @Test
  public void testIceMessageObjectIsSentAsJsonText() throws Exception {
    gameConnected();

    instance.iceMsg(9, Map.of("a", 1));

    assertEquals(List.of("IceMsg", 9, "{\"a\":1}"), readMessage());
  }

  @Test
  public void testJoinGameGoesToTheGameWithThePeersId() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);

    assertEquals(List.of("JoinGame", "host", 3), readMessage());
  }

  @Test
  public void testIceServersGoToTheGameAsJsonText() throws Exception {
    gameConnected();
    CoturnServer server = new CoturnServer();
    server.setUsername("0:1234");
    server.setCredential("secret");
    server.setUrls(Set.of(URI.create("turn://relay.example:3478?transport=udp")));

    instance.setIceServers(iceServers(server));

    List<Object> message = readMessage();
    assertEquals("IceServers", message.get(0));
    String json = (String) message.get(1);
    assertTrue(json.contains("turn://relay.example:3478?transport=udp"), json);
    assertTrue(json.contains("0:1234"), json);
  }

  @Test
  public void testAnIceMessageGivenAsTextIsPassedAsIs() throws Exception {
    gameConnected();
    instance.iceMsg(9, "{\"b\":2}");

    assertEquals(List.of("IceMsg", 9, "{\"b\":2}"), readMessage());
  }

  @Test
  public void testAnIceMessageThatCantBeWrittenIsDroppedAndTheNextOneArrives() throws Exception {
    gameConnected();
    instance.iceMsg(9, new Object());
    instance.iceMsg(9, "{}");

    assertEquals(List.of("IceMsg", 9, "{}"), readMessage());
  }

  @Test
  public void testAStreamThatIsntGpgNetClosesTheConnection() throws Exception {
    game.getOutputStream().write(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
    game.getOutputStream().flush();
    game.setSoTimeout(WAIT_MILLIS);

    assertEquals(-1, fromClient.read());
    verify(callbacks, never()).onGpgNetMessageReceived(any(), any());
  }

  @Test
  public void testTheDecoderWaitsForEveryPartOfAMessage() {
    byte[] whole = frame("Cmd", 7, "text", 8);
    EmbeddedChannel channel = new EmbeddedChannel(new BuiltInNetworkProxy.GpgNetDecoder());
    for (int i = 0; i < whole.length - 1; i++) {
      channel.writeInbound(Unpooled.wrappedBuffer(whole, i, 1));
      assertNull(channel.readInbound(), "a message out after byte " + i);
    }
    channel.writeInbound(Unpooled.wrappedBuffer(whole, whole.length - 1, 1));

    GpgGameOutboundMessage message = channel.readInbound();
    assertEquals("Cmd", message.getCommand());
    assertEquals(List.of(7, "text", 8), message.getArgs());
  }

  @Test
  public void testTheDecoderRefusesANegativeArgumentCount() {
    byte[] bad = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN).putInt(3).put("Cmd".getBytes(StandardCharsets.UTF_8))
        .putInt(-1).array();
    EmbeddedChannel channel = new EmbeddedChannel(new BuiltInNetworkProxy.GpgNetDecoder());

    assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(bad)));
  }

  @Test
  public void testRelayOnlyIsPassedToTheGame() throws Exception {
    instance.start(2001, true, callbacks).get();

    assertEquals(List.of("/nativenet", "/nativenetrelay"), instance.gameArguments());
  }

  @Test
  public void testACustomGamesLobbyIsNotInMatchmakerMode() throws Exception {
    instance.setLobbyInitMode("normal");

    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals(List.of("CreateLobby", 0, 0, "junit", 5, 1), readMessage());
  }

  @Test
  public void testTheDecoderRefusesAnOversizedField() {
    byte[] bad = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(Integer.MAX_VALUE).array();
    EmbeddedChannel channel = new EmbeddedChannel(new BuiltInNetworkProxy.GpgNetDecoder());

    assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(bad)));
  }

  @Test
  public void testAnIceServerListThatCantBeWrittenIsNotSent() throws Exception {
    ObjectMapper failing = mock(ObjectMapper.class);
    when(failing.writeValueAsString(any())).thenThrow(new com.fasterxml.jackson.core.JsonGenerationException("broken", (com.fasterxml.jackson.core.JsonGenerator) null));
    BuiltInNetworkProxy adapter = new BuiltInNetworkProxy(playerService, failing);
    int port = adapter.start(2002, false, callbacks).get();
    try (Socket other = new Socket(InetAddress.getLoopbackAddress(), port)) {
      DataInputStream in = new DataInputStream(other.getInputStream());
      // The connection to the game works first: Idle gets the lobby setup back, so a frame from the list below
      // would arrive.
      other.getOutputStream().write(frame("GameState", "Idle"));
      other.getOutputStream().flush();
      assertEquals(List.of("IceServers", "[]"), readMessage(other, in));
      assertEquals("CreateLobby", readMessage(other, in).get(0));

      CoturnServer server = new CoturnServer();
      server.setUsername("0:1234");
      server.setCredential("secret");
      server.setUrls(Set.of(URI.create("turn://relay.example:3478")));
      adapter.setIceServers(iceServers(server));

      other.setSoTimeout(500);
      assertThrows(SocketTimeoutException.class, in::readInt);
    } finally {
      adapter.quit();
    }
  }

  @Test
  public void testNothingIsSentAfterStop() throws Exception {
    instance.quit();

    instance.connectToPeer("other", 9, true);

    assertClosed(game);
  }

  @Test
  public void testTheGameRunsItsOwnNetwork() {
    assertEquals(List.of("/nativenet"), instance.gameArguments());
  }

  @Test
  public void testTheGamesMessagesReachTheClientThroughTheAdaptersCallbacks() throws Exception {
    IceAdapter iceAdapter = mock(IceAdapter.class);
    instance.quit();
    game.close();
    int port = instance.start(2007, false, new IceAdapterCallbacks(iceAdapter, mock(FafServerAccessor.class))).get();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());

    sendFromGame("GameFull");

    verify(iceAdapter, timeout(WAIT_MILLIS)).onGpgGameMessage(
        argThat(message -> "GameFull".equals(message.getCommand()) && message.getTarget() == MessageTarget.GAME));
  }

  @Test
  public void testAGameIceMessageGoesOnAsAGpgNetMessageWithItsText() throws Exception {
    sendFromGame("IceMsg", 9, "{\"type\":\"offer\"}");

    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived("IceMsg", List.of(9, "{\"type\":\"offer\"}"));
    verify(callbacks, never()).onIceMsg(anyLong(), anyLong(), any());
  }

  @Test
  public void testASecondConnectionIsRefusedAndTheGameKeepsItsPlace() throws Exception {
    gameConnected();
    try (Socket second = new Socket(InetAddress.getLoopbackAddress(), game.getPort())) {
      second.setSoTimeout(WAIT_MILLIS);
      assertEquals(-1, second.getInputStream().read());
    }

    sendFromGame("GameState", "Idle");
    assertEquals(List.of("IceServers", "[]"), readMessage());
  }

  @Test
  public void testAGameDoesntGetTheTurnCredentialsOfTheGameBefore() throws Exception {
    CoturnServer server = new CoturnServer();
    server.setUsername("0:1234");
    server.setCredential("secret");
    server.setUrls(Set.of(URI.create("turn://relay.example:3478")));
    instance.setIceServers(iceServers(server));
    game.close();

    int port = instance.start(2003, false, callbacks).get();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
  }

  @Test
  public void testStopWhileThePortOpensClosesThePort() throws Exception {
    CompletableFuture<Integer> opening = instance.start(2004, false, callbacks);
    instance.quit();

    // The start either failed while its port opened, or opened it before the stop closed it.
    Throwable failure = failureOf(opening);
    int port = failure == null
        ? opening.join()
        : assertInstanceOf(BuiltInNetworkProxy.StoppedWhileOpeningException.class, failure).port;
    assertPortCloses(port);
  }

  @Test
  public void testTheLobbyServersMessagesWaitForTheGamesLobby() throws Exception {
    instance.hostGame("map");
    instance.connectToPeer("other", 9, true);
    sendFromGame("GameState", "Idle");
    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals("CreateLobby", readMessage().getFirst());
    game.setSoTimeout(300);
    assertThrows(SocketTimeoutException.class, fromClient::readInt);

    sendFromGame("GameState", "Lobby");

    assertEquals(List.of("HostGame", "map"), readMessage());
    assertEquals(List.of("ConnectToPeer", "other", 9, 1), readMessage());
  }

  @Test
  public void testMessagesHeldBeyondTheLimitAreDroppedAndTheRestArrive() throws Exception {
    for (int i = 0; i < BuiltInNetworkProxy.MAX_HELD_MESSAGES + 5; i++) {
      instance.disconnectFromPeer(i);
    }

    sendFromGame("GameState", "Lobby");

    for (int i = 0; i < BuiltInNetworkProxy.MAX_HELD_MESSAGES; i++) {
      assertEquals(List.of("DisconnectFromPeer", i), readMessage());
    }
    instance.joinGame("host", 3);
    assertEquals(List.of("JoinGame", "host", 3), readMessage());
  }

  @Test
  public void testACallbackThatFailsDoesntCloseTheGamesConnection() throws Exception {
    doThrow(new IllegalStateException("not connected")).when(callbacks).onGpgNetMessageReceived(eq("GameState"), any());

    sendFromGame("GameState", "Idle");
    sendFromGame("GameState", "Lobby");
    instance.joinGame("host", 3);

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals("CreateLobby", readMessage().getFirst());
    assertEquals(List.of("JoinGame", "host", 3), readMessage());
  }

  @Test
  public void testOverlappingStartsLeaveOnlyTheLastPortOpen() throws Exception {
    game.close();
    CompletableFuture<Integer> earlier = instance.start(2005, false, callbacks);
    CompletableFuture<Integer> later = instance.start(2006, false, callbacks);

    int port = later.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    // The earlier start either failed while its port opened, or opened it before the later start closed it.
    Throwable earlierFailure = failureOf(earlier);
    int earlierPort = earlierFailure == null
        ? earlier.join()
        : assertInstanceOf(BuiltInNetworkProxy.StoppedWhileOpeningException.class, earlierFailure).port;
    assertPortCloses(earlierPort);

    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
    sendFromGame("GameState", "Idle");
    assertEquals(List.of("IceServers", "[]"), readMessage());
  }

  @Test
  public void testAGameThatStopsReadingHasItsConnectionClosed() throws Exception {
    gameConnected();
    String bigMessage = "x".repeat(8 * 1024);
    // Far more than the queue and the socket buffers hold together, none of it read.
    int sent = 5 * BuiltInNetworkProxy.MAX_QUEUED_MESSAGES;
    for (int i = 0; i < sent; i++) {
      instance.iceMsg(9, bigMessage);
    }

    long received = 0;
    game.setSoTimeout(WAIT_MILLIS);
    InputStream in = game.getInputStream();
    byte[] buffer = new byte[64 * 1024];
    try {
      for (int read; (read = in.read(buffer)) >= 0; ) {
        received += read;
      }
    } catch (SocketException e) {
      // Closed with unread data: Windows resets the connection instead of ending it.
    }
    assertTrue(received < (long) sent * bigMessage.length(), "received " + received + " bytes");
  }

  /** How the start ended: its exception as thrown, or null when it succeeded. */
  private static Throwable failureOf(CompletableFuture<Integer> start) throws Exception {
    return start.handle((_, error) -> error).get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
  }

  /** The connection ends without another message: a clean end, or a reset where unread data was dropped (Windows). */
  private static void assertClosed(Socket socket) throws IOException {
    socket.setSoTimeout(WAIT_MILLIS);
    try {
      assertEquals(-1, socket.getInputStream().read());
    } catch (SocketException reset) {
      // Closed with a reset instead of an end.
    }
  }

  /** Connecting to this port is refused within a second. */
  private static void assertPortCloses(int port) {
    assertThrows(ConnectException.class, () -> {
      for (int i = 0; i < 50; i++) {
        try (Socket late = new Socket(InetAddress.getLoopbackAddress(), port)) {
          Thread.sleep(20);
        }
      }
    });
  }

  @Test
  public void testTheDecoderRefusesTooManyArguments() {
    byte[] bad = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN).putInt(3).put("Cmd".getBytes(StandardCharsets.UTF_8))
        .putInt(100_000).array();
    EmbeddedChannel channel = new EmbeddedChannel(new BuiltInNetworkProxy.GpgNetDecoder());

    assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(bad)));
  }

  @Test
  public void testTheDecoderRefusesAMessageThatNeverEnds() {
    // 1024 string arguments of 17 KiB each that never all arrive: more than the limit is buffered without an end.
    ByteBuffer start = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN).putInt(3).put("Cmd".getBytes(StandardCharsets.UTF_8))
        .putInt(1024);
    EmbeddedChannel channel = new EmbeddedChannel(new BuiltInNetworkProxy.GpgNetDecoder());
    channel.writeInbound(Unpooled.wrappedBuffer(start.array()));
    ByteBuffer arg = ByteBuffer.allocate(5 + 17 * 1024).order(ByteOrder.LITTLE_ENDIAN).put((byte) 1).putInt(17 * 1024);

    assertThrows(DecoderException.class, () -> {
      for (int i = 0; i < 1023; i++) {
        channel.writeInbound(Unpooled.wrappedBuffer(arg.array()));
      }
    });
  }
}
