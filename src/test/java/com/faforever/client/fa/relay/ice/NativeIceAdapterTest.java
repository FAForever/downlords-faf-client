package com.faforever.client.fa.relay.ice;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.GameFullNotifier;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.player.PlayerService;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.MessageTarget;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class NativeIceAdapterTest extends ServiceTest {

  private static final int WAIT_MILLIS = 5000;

  @Mock
  private PlayerService playerService;
  @Mock
  private FafServerAccessor fafServerAccessor;
  @Mock
  private GameFullNotifier gameFullNotifier;

  private NativeIceAdapter instance;
  private Socket game;
  private DataInputStream fromClient;

  @BeforeEach
  public void setUp() throws Exception {
    PlayerInfo player = mock(PlayerInfo.class);
    lenient().when(player.getUsername()).thenReturn("junit");
    lenient().when(player.getId()).thenReturn(5);
    lenient().when(playerService.getCurrentPlayer()).thenReturn(player);

    instance = new NativeIceAdapter(playerService, fafServerAccessor, Mappers.getMapper(IceServerMapper.class),
                                    new ObjectMapper(), gameFullNotifier);
    instance.setGameType(GameType.MATCHMAKER);

    int port = instance.start(2000, false).get();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
  }

  @AfterEach
  public void tearDown() throws IOException {
    instance.stop();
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
    verify(fafServerAccessor, timeout(WAIT_MILLIS)).sendGpgMessage(any());
  }

  @Test
  public void testIdleGetsIceServersThenCreateLobby() throws Exception {
    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals(List.of("CreateLobby", 1, 0, "junit", 5, 1), readMessage());
  }

  @Test
  public void testGameMessagesGoToTheServerUnchanged() throws Exception {
    sendFromGame("IceMsg", 7, "{\"a\":1}");

    ArgumentCaptor<GpgGameOutboundMessage> captor = ArgumentCaptor.forClass(GpgGameOutboundMessage.class);
    verify(fafServerAccessor, timeout(WAIT_MILLIS)).sendGpgMessage(captor.capture());
    assertEquals("IceMsg", captor.getValue().getCommand());
    assertEquals(List.of(7, "{\"a\":1}"), captor.getValue().getArgs());
    assertEquals(MessageTarget.GAME, captor.getValue().getTarget());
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

    ArgumentCaptor<GpgGameOutboundMessage> captor = ArgumentCaptor.forClass(GpgGameOutboundMessage.class);
    verify(fafServerAccessor, timeout(WAIT_MILLIS).times(2)).sendGpgMessage(captor.capture());
    assertEquals(List.of(7, "{\"a\":1}"), captor.getAllValues().get(0).getArgs());
    assertEquals("GameState", captor.getAllValues().get(1).getCommand());
    assertEquals(List.of("Lobby"), captor.getAllValues().get(1).getArgs());
  }

  @Test
  public void testGameFullStaysInTheClient() throws Exception {
    sendFromGame("GameFull");

    verify(gameFullNotifier, timeout(WAIT_MILLIS)).onGameFull();
    verify(fafServerAccessor, after(200).never()).sendGpgMessage(any());
  }

  @Test
  public void testConnectToPeerSendsOfferAsInt() throws Exception {
    sendFromGame("GameState", "Lobby");
    verify(fafServerAccessor, timeout(WAIT_MILLIS)).sendGpgMessage(any());

    instance.connectToPeer("other", 9, true);

    assertEquals(List.of("ConnectToPeer", "other", 9, 1), readMessage());
  }

  @Test
  public void testIceMessageObjectIsSentAsJsonText() throws Exception {
    sendFromGame("GameState", "Lobby");
    verify(fafServerAccessor, timeout(WAIT_MILLIS)).sendGpgMessage(any());

    instance.iceMsg(9, java.util.Map.of("a", 1));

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
    server.setUrls(java.util.Set.of(java.net.URI.create("turn://relay.example:3478?transport=udp")));

    instance.setIceServers(List.of(server));

    List<Object> message = readMessage();
    assertEquals("IceServers", message.get(0));
    String json = (String) message.get(1);
    assertTrue(json.contains("turn://relay.example:3478?transport=udp"), json);
    assertTrue(json.contains("0:1234"), json);
  }

  @Test
  public void testTheAdapterStateChangesNothing() throws Exception {
    instance.onIceAdapterStateChanged("Disconnected");

    verify(fafServerAccessor, after(200).never()).sendGpgMessage(any());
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
    verify(fafServerAccessor, never()).sendGpgMessage(any());
  }

  @Test
  public void testTheDecoderWaitsForEveryPartOfAMessage() {
    byte[] whole = frame("Cmd", 7, "text", 8);
    EmbeddedChannel channel = new EmbeddedChannel(new NativeIceAdapter.GpgNetDecoder());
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
    EmbeddedChannel channel = new EmbeddedChannel(new NativeIceAdapter.GpgNetDecoder());

    assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(bad)));
  }

  @Test
  public void testRelayOnlyIsPassedToTheGame() throws Exception {
    instance.start(2001, true).get();

    assertEquals(List.of("/nativenet", "/nativenetrelay"), instance.gameArguments());
  }

  @Test
  public void testACustomGamesLobbyIsNotInMatchmakerMode() throws Exception {
    instance.setGameType(GameType.CUSTOM);

    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals(List.of("CreateLobby", 0, 0, "junit", 5, 1), readMessage());
  }

  @Test
  public void testTheDecoderRefusesAnOversizedField() {
    byte[] bad = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(Integer.MAX_VALUE).array();
    EmbeddedChannel channel = new EmbeddedChannel(new NativeIceAdapter.GpgNetDecoder());

    assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(bad)));
  }

  @Test
  public void testAnIceServerListThatCantBeWrittenIsNotSent() throws Exception {
    ObjectMapper failing = mock(ObjectMapper.class);
    when(failing.writeValueAsString(any())).thenThrow(new com.fasterxml.jackson.core.JsonGenerationException("broken", (com.fasterxml.jackson.core.JsonGenerator) null));
    NativeIceAdapter adapter = new NativeIceAdapter(playerService, fafServerAccessor, Mappers.getMapper(IceServerMapper.class),
                                                    failing, gameFullNotifier);
    int port = adapter.start(2002, false).get();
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
      server.setUrls(java.util.Set.of(java.net.URI.create("turn://relay.example:3478")));
      adapter.setIceServers(List.of(server));

      other.setSoTimeout(500);
      assertThrows(SocketTimeoutException.class, in::readInt);
    } finally {
      adapter.stop();
    }
  }

  @Test
  public void testNothingIsSentAfterStop() throws Exception {
    instance.stop();

    instance.connectToPeer("other", 9, true);

    verify(fafServerAccessor, never()).sendGpgMessage(any());
  }

  @Test
  public void testTheGameRunsItsOwnNetwork() {
    assertEquals(List.of("/nativenet"), instance.gameArguments());
  }

  @Test
  public void testAGameIceMessageGoesToTheServerAsText() throws Exception {
    sendFromGame("IceMsg", 9, "{\"type\":\"offer\"}");

    ArgumentCaptor<GpgGameOutboundMessage> captor = ArgumentCaptor.forClass(GpgGameOutboundMessage.class);
    verify(fafServerAccessor, timeout(WAIT_MILLIS)).sendGpgMessage(captor.capture());
    assertEquals(List.of(9, "{\"type\":\"offer\"}"), captor.getValue().getArgs());
    verify(fafServerAccessor, never()).sendIceMessage(anyInt(), any());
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
    server.setUrls(java.util.Set.of(java.net.URI.create("turn://relay.example:3478")));
    instance.setIceServers(List.of(server));
    game.close();

    int port = instance.start(2003, false).get();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
  }

  @Test
  public void testStopWhileThePortOpensFailsTheStartAndClosesThePort() throws Exception {
    CompletableFuture<Integer> opening = instance.start(2004, false);
    instance.stop();

    NativeIceAdapter.StoppedWhileOpeningException stopped =
        assertInstanceOf(NativeIceAdapter.StoppedWhileOpeningException.class, failureOf(opening));
    assertPortCloses(stopped.port);
  }

  @Test
  public void testOverlappingStartsLeaveOnlyTheLastPortOpen() throws Exception {
    game.close();
    CompletableFuture<Integer> earlier = instance.start(2005, false);
    CompletableFuture<Integer> later = instance.start(2006, false);

    int port = later.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
    // The earlier start either failed while its port opened, or opened it before the later start closed it.
    Throwable earlierFailure = failureOf(earlier);
    int earlierPort = earlierFailure == null
        ? earlier.join()
        : assertInstanceOf(NativeIceAdapter.StoppedWhileOpeningException.class, earlierFailure).port;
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
    int sent = 5 * NativeIceAdapter.MAX_QUEUED_MESSAGES;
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
    EmbeddedChannel channel = new EmbeddedChannel(new NativeIceAdapter.GpgNetDecoder());

    assertThrows(DecoderException.class, () -> channel.writeInbound(Unpooled.wrappedBuffer(bad)));
  }

  @Test
  public void testTheDecoderRefusesAMessageThatNeverEnds() {
    // 1024 string arguments of 17 KiB each that never all arrive: more than the limit is buffered without an end.
    ByteBuffer start = ByteBuffer.allocate(11).order(ByteOrder.LITTLE_ENDIAN).putInt(3).put("Cmd".getBytes(StandardCharsets.UTF_8))
        .putInt(1024);
    EmbeddedChannel channel = new EmbeddedChannel(new NativeIceAdapter.GpgNetDecoder());
    channel.writeInbound(Unpooled.wrappedBuffer(start.array()));
    ByteBuffer arg = ByteBuffer.allocate(5 + 17 * 1024).order(ByteOrder.LITTLE_ENDIAN).put((byte) 1).putInt(17 * 1024);

    assertThrows(DecoderException.class, () -> {
      for (int i = 0; i < 1023; i++) {
        channel.writeInbound(Unpooled.wrappedBuffer(arg.array()));
      }
    });
  }
}
