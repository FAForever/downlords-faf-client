package com.faforever.client.fa.relay.ice;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.DataPrefs;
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
import org.testfx.util.WaitForAsyncUtils;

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
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

public class BuiltInNetworkProxyTest extends ServiceTest {

  private static final int WAIT_MILLIS = 5000;
  private static final int LOAD_MILLIS = 200;

  @Mock
  private PlayerService playerService;
  @Mock
  private IceAdapterCallbacks callbacks;

  private final DataPrefs dataPrefs = new DataPrefs();

  private BuiltInNetworkProxy instance;
  private Socket game;
  private DataInputStream fromClient;
  private int offers;

  @BeforeEach
  public void setUp() throws Exception {
    PlayerInfo player = mock(PlayerInfo.class);
    lenient().when(player.getUsername()).thenReturn("junit");
    lenient().when(player.getId()).thenReturn(5);
    lenient().when(playerService.getCurrentPlayer()).thenReturn(player);

    dataPrefs.setBaseDataDirectory(Path.of("faf data"));
    instance = new BuiltInNetworkProxy(playerService, new ObjectMapper(), dataPrefs);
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
    instance.quit();
    instance.start(2001, true, callbacks).get();

    assertEquals(List.of("/nativenet", "/nativenetrelay", "/rejoinoffer"), instance.gameArguments().subList(0, 3));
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
  public void testAnIceServerListThatCantBeWrittenFailsAndIsNotSent() throws Exception {
    ObjectMapper failing = mock(ObjectMapper.class);
    when(failing.writeValueAsString(any())).thenThrow(new com.fasterxml.jackson.core.JsonGenerationException("broken", (com.fasterxml.jackson.core.JsonGenerator) null));
    BuiltInNetworkProxy adapter = new BuiltInNetworkProxy(playerService, failing, dataPrefs);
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
      List<Map<String, Object>> list = iceServers(server);
      assertThrows(IllegalArgumentException.class, () -> adapter.setIceServers(list));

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
  public void testTheGameRunsItsOwnNetworkAndOffersAReturn() {
    assertEquals(FIRST_START, instance.gameArguments());
  }

  private static final List<String> FIRST_START = List.of("/nativenet", "/rejoinoffer", "/rejoinkeyfile",
                                                          Path.of("faf data", "rejoin-seat-5.key").toAbsolutePath()
                                                              .toString(), "/con",
                                                          "net_PeerFeatures=1;net_RejoinAccept=1;net_SessionSave=0");

  /** The game gets its peers from the lobby server and offers a return: this player has source 1. */
  private void playMatch() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    instance.connectToPeer("other", 9, true);
    instance.connectToPeer("left", 12, false);
    instance.disconnectFromPeer(12);
    for (String command : List.of("JoinGame", "ConnectToPeer", "ConnectToPeer", "DisconnectFromPeer")) {
      assertEquals(command, readMessage().getFirst());
    }
    offerReturn("1", "3=0,5=1,9=2,12=3");
  }

  private void offerReturn(Object... args) throws Exception {
    sendFromGame("RejoinOffer", args);
    String after = "offer %d".formatted(++offers);
    sendFromGame("After", after);
    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived("After", List.of(after));
  }

  private void reconnectGame() throws IOException {
    int port = game.getPort();
    game.close();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
  }

  @Test
  public void testAGameThatMadeNoOfferCantReturn() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);

    assertFalse(instance.canReturn());
    assertThrows(IllegalStateException.class, instance::returnArguments);
  }

  @Test
  public void testTheOfferIsForTheClientAlone() throws Exception {
    playMatch();

    assertTrue(instance.canReturn());
    assertEquals(Optional.of(Duration.ofMinutes(5)), instance.returnTimeLeft());
    verify(callbacks, never()).onGpgNetMessageReceived(eq("RejoinOffer"), any());
  }

  @Test
  public void testAnOfferWithNumbersAsIntsIsTaken() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn(1, "3=0,5=1");

    assertEquals(List.of("/rejoin", "3=0", "1", "0"), rejoinArguments(instance.returnArguments()));
  }

  @Test
  public void testAnOfferThatCantBeReadIsIgnored() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    sendFromGame("RejoinOffer");
    sendFromGame("RejoinOffer", "1");
    sendFromGame("RejoinOffer", "1", "");
    sendFromGame("RejoinOffer", "1", "3=0,5");
    sendFromGame("RejoinOffer", "1", "3=99999999999");
    sendFromGame("RejoinOffer", "1", "3=0,5=1", "-1");
    offerReturn("/x", "3=0,5=1");

    assertFalse(instance.canReturn());
  }

  @Test
  public void testAMatchWithoutATimeLimitCanAlwaysBeReturnedTo() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn("1", "3=0,5=1", "0");

    instance.returnArguments();
    reconnectGame();
    assertEquals("IceServers", readMessage().getFirst());

    assertTrue(instance.canReturn());
    assertEquals(Optional.empty(), instance.returnTimeLeft());
  }

  /** The game crashes, is started again and loads for a while; it doesn't play yet. */
  private void crashAndLoad() throws Exception {
    game.close();
    instance.returnArguments();
    reconnectGame();
    assertEquals("IceServers", readMessage().getFirst());
    Thread.sleep(LOAD_MILLIS);
  }

  private void assertTimeLeft(Duration atLeast, Duration atMost) {
    Duration left = instance.returnTimeLeft().orElseThrow();
    assertTrue(left.compareTo(atLeast) >= 0 && left.compareTo(atMost) <= 0,
               "%s is not between %s and %s".formatted(left, atLeast, atMost));
  }

  @Test
  public void testTheTimeAwayCountsUntilTheGamePlaysAgain() throws Exception {
    Duration limit = Duration.ofSeconds(120);
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn("1", "3=0,5=1", "120");
    assertEquals(Optional.of(limit), instance.returnTimeLeft());

    long crashed = System.nanoTime();
    crashAndLoad();
    offerReturn("1", "3=0,5=1", "120");
    Duration longest = Duration.ofNanos(System.nanoTime() - crashed);
    Duration left = instance.returnTimeLeft().orElseThrow();
    assertTimeLeft(limit.minus(longest), limit.minusMillis(LOAD_MILLIS));

    // It plays, which costs nothing
    Thread.sleep(LOAD_MILLIS);
    assertEquals(Optional.of(left), instance.returnTimeLeft());

    // The second time it crashes once more on the way back
    crashed = System.nanoTime();
    crashAndLoad();
    crashAndLoad();
    offerReturn("1", "3=0,5=1", "120");
    longest = longest.plusNanos(System.nanoTime() - crashed);
    assertTimeLeft(limit.minus(longest), limit.minusMillis(3 * LOAD_MILLIS));
  }

  @Test
  public void testAGameThatMakesNoOfferAfterItsReturnIsStillAway() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn("1", "3=0,5=1", "1");

    crashAndLoad();
    WaitForAsyncUtils.waitFor(WAIT_MILLIS, TimeUnit.MILLISECONDS, () -> !instance.canReturn());

    assertEquals(Optional.of(Duration.ZERO), instance.returnTimeLeft());
  }

  @Test
  public void testAnOfferDuringTheMatchKeepsTheTimeLeft() throws Exception {
    playMatch();
    offerReturn("1", "3=0,5=1,9=2", "120");

    assertEquals(Optional.of(Duration.ofMinutes(5)), instance.returnTimeLeft());
  }

  @Test
  public void testAPlayerWhoIsNotInTheLastOfferIsLeftOut() throws Exception {
    playMatch();
    offerReturn("1", "5=1,9=2");

    assertEquals(List.of("/rejoin", "9=2", "1", "0"), rejoinArguments(instance.returnArguments()));
    reconnectGame();
    assertEquals("IceServers", readMessage().getFirst());
    assertEquals("CreateLobby", readMessage().getFirst());
    assertEquals(List.of("ConnectToPeer", "other", 9, 1), readMessage());

    offerReturn("1", "5=1");
    assertFalse(instance.canReturn());
  }

  @Test
  public void testAMatchThatWaitedLongEnoughIsNotReturnedTo() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn("1", "3=0,5=1", "1");

    game.close();
    WaitForAsyncUtils.waitFor(WAIT_MILLIS, TimeUnit.MILLISECONDS, () -> !instance.canReturn());

    assertThrows(IllegalStateException.class, instance::returnArguments);
  }

  @Test
  public void testWithNoOtherPlayerLeftThereIsNothingToReturnTo() throws Exception {
    playMatch();
    instance.disconnectFromPeer(3);
    assertTrue(instance.canReturn());
    instance.disconnectFromPeer(9);

    assertFalse(instance.canReturn());
  }

  @Test
  public void testAnOfferForNobodyElseClosesTheWayBack() throws Exception {
    playMatch();
    assertTrue(instance.canReturn());
    offerReturn("1", "5=1", "300");

    assertFalse(instance.canReturn());
    assertThrows(IllegalStateException.class, instance::returnArguments);
  }

  @Test
  public void testADecidedMatchIsNotReturnedTo() throws Exception {
    playMatch();
    sendFromGame("GameEnded");

    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived("GameEnded", List.of());
    assertFalse(instance.canReturn());
  }

  private static List<String> rejoinArguments(List<String> arguments) {
    return arguments.subList(arguments.indexOf("/rejoin"), arguments.size());
  }

  @Test
  public void testAReturnStartsWithTheFirstStartsArgumentsAndThePlayersStillThere() throws Exception {
    playMatch();

    List<String> arguments = instance.returnArguments();

    assertEquals(FIRST_START, arguments.subList(0, FIRST_START.size()));
    assertEquals(List.of("/rejoin", "3=0,9=2", "1", "0"), rejoinArguments(arguments));
  }

  @Test
  public void testAGameThatIsBackGetsItsLobbyAndPeersAgainWithoutAsking() throws Exception {
    playMatch();
    instance.returnArguments();
    reconnectGame();

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals(List.of("CreateLobby", 1, 0, "junit", 5, 1), readMessage());
    assertEquals(List.of("JoinGame", "host", 3), readMessage());
    assertEquals(List.of("ConnectToPeer", "other", 9, 1), readMessage());

    instance.iceMsg(9, "{}");
    assertEquals(List.of("IceMsg", 9, "{}"), readMessage());
    sendFromGame("IceMsg", 9, "{\"back\":1}");
    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived("IceMsg", List.of(9, "{\"back\":1}"));
  }

  @Test
  public void testOnlyOneGameComesBackPerReturn() throws Exception {
    playMatch();
    int port = game.getPort();
    game.close();
    try (Socket stranger = new Socket(InetAddress.getLoopbackAddress(), port)) {
      stranger.setSoTimeout(WAIT_MILLIS);
      assertEquals(-1, stranger.getInputStream().read());
    }

    instance.returnArguments();
    reconnectGame();
    assertEquals("IceServers", readMessage().getFirst());
    try (Socket second = new Socket(InetAddress.getLoopbackAddress(), port)) {
      second.setSoTimeout(WAIT_MILLIS);
      assertEquals(-1, second.getInputStream().read());
    }
  }

  @Test
  public void testAGameThatCrashesAgainCanReturnAgain() throws Exception {
    playMatch();
    for (int i = 0; i < 2; i++) {
      assertEquals(List.of("/rejoin", "3=0,9=2", "1", "0"), rejoinArguments(instance.returnArguments()));
      reconnectGame();
      for (String command : List.of("IceServers", "CreateLobby", "JoinGame", "ConnectToPeer")) {
        assertEquals(command, readMessage().getFirst());
      }
    }
  }

  /** The game crashes, is started again and connects, but isn't let back in; its message box stays open. */
  private void failReturn(Object... args) throws Exception {
    crashAndLoad();
    sendFromGame("RejoinFailed", args);
    String after = "offer %d".formatted(++offers);
    sendFromGame("After", after);
    verify(callbacks, timeout(WAIT_MILLIS)).onGpgNetMessageReceived("After", List.of(after));
  }

  @Test
  public void testAReturnThatMayWorkLaterCanBeTriedAgain() throws Exception {
    playMatch();
    assertEquals(Optional.empty(), instance.returnRetryReason());

    failReturn("0", "Not every player answered.");

    assertTrue(instance.canReturn());
    assertEquals(Optional.of("Not every player answered."), instance.returnRetryReason());
    verify(callbacks, never()).onGpgNetMessageReceived(eq("RejoinFailed"), any());

    // The second try fails otherwise: the reason was the first one's
    crashAndLoad();
    assertEquals(Optional.empty(), instance.returnRetryReason());
    assertTrue(instance.canReturn());
  }

  @Test
  public void testAReturnThatFailedForGoodClosesTheWayBack() throws Exception {
    playMatch();

    failReturn("1", "A player voted to eject you, so you cannot take your seat back.");

    assertFalse(instance.canReturn());
    assertEquals(Optional.empty(), instance.returnRetryReason());
  }

  @Test
  public void testAFailedReturnThatCantBeReadIsForGood() throws Exception {
    playMatch();

    failReturn();

    assertFalse(instance.canReturn());
  }

  @Test
  public void testTheTimeAwayGoesOnWhileAFailedReturnIsShown() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn("1", "3=0,5=1", "3");
    failReturn("0", "Not every player answered.");
    assertTrue(instance.canReturn());
    Duration left = instance.returnTimeLeft().orElseThrow();

    Thread.sleep(LOAD_MILLIS);
    assertTimeLeft(Duration.ZERO, left.minusMillis(LOAD_MILLIS));

    WaitForAsyncUtils.waitFor(WAIT_MILLIS, TimeUnit.MILLISECONDS, () -> !instance.canReturn());
  }

  @Test
  public void testTheNextGameKnowsNothingOfTheOneBefore() throws Exception {
    playMatch();
    instance.quit();
    assertFalse(instance.canReturn());

    instance.start(2008, false, callbacks).get();
    instance.joinGame("host", 3);

    assertFalse(instance.canReturn());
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
    instance.quit();
    game.close();

    int port = instance.start(2003, false, callbacks).get();
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());
    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
  }

  @Test
  public void testStopWhileThePortOpensFailsTheStartOrClosesItsPort() throws Exception {
    CompletableFuture<Integer> opening = instance.start(2004, false, callbacks);
    instance.quit();

    // The start either failed while its port opened, or opened it before the stop closed it.
    Throwable failure = failureOf(opening);
    if (failure == null) {
      assertPortCloses(opening.get(15, TimeUnit.SECONDS));
    } else {
      assertInstanceOf(IllegalStateException.class, failure);
    }
  }

  @Test
  public void testTheLobbyServersMessagesGoStraightToTheGame() throws Exception {
    sendFromGame("GameState", "Idle");
    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals("CreateLobby", readMessage().getFirst());

    instance.hostGame("map");
    instance.connectToPeer("other", 9, true);

    assertEquals(List.of("HostGame", "map"), readMessage());
    assertEquals(List.of("ConnectToPeer", "other", 9, 1), readMessage());
  }

  @Test
  public void testAMessageBeforeTheGameConnectsIsNotSentToIt() throws Exception {
    instance.quit();
    game.close();
    int port = instance.start(2006, false, callbacks).get();
    instance.hostGame("map");
    game = new Socket(InetAddress.getLoopbackAddress(), port);
    fromClient = new DataInputStream(game.getInputStream());

    sendFromGame("GameState", "Idle");

    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals("CreateLobby", readMessage().getFirst());
    game.setSoTimeout(300);
    assertThrows(SocketTimeoutException.class, fromClient::readInt);
  }

  @Test
  public void testACallbackThatFailsDoesntCloseTheGamesConnection() throws Exception {
    doThrow(new IllegalStateException("not connected")).when(callbacks).onGpgNetMessageReceived(eq("GameState"), any());

    sendFromGame("GameState", "Idle");
    assertEquals(List.of("IceServers", "[]"), readMessage());
    assertEquals("CreateLobby", readMessage().getFirst());
    sendFromGame("GameState", "Lobby");
    instance.joinGame("host", 3);

    assertEquals(List.of("JoinGame", "host", 3), readMessage());
  }

  @Test
  public void testAStartWhileStartedFailsAndLeavesTheGamesConnection() throws Exception {
    CompletableFuture<Integer> second = instance.start(2005, false, callbacks);

    assertInstanceOf(IllegalStateException.class, failureOf(second));
    sendFromGame("GameState", "Idle");
    assertEquals(List.of("IceServers", "[]"), readMessage());
  }

  @Test
  public void testAGameThatStopsReadingHasItsConnectionClosed() throws Exception {
    gameConnected();
    instance.joinGame("host", 3);
    offerReturn("1", "3=0,5=1", "120");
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
    // The time away runs from here
    assertTrue(instance.returnTimeLeft().orElseThrow().compareTo(Duration.ofSeconds(120)) < 0);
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
