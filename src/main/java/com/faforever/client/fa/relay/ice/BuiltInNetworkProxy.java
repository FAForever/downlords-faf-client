package com.faforever.client.fa.relay.ice;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.player.PlayerService;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.MessageTarget;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reactivestreams.Publisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.netty.Connection;
import reactor.netty.DisposableServer;
import reactor.netty.NettyInbound;
import reactor.netty.NettyOutbound;
import reactor.netty.tcp.TcpServer;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Stands in for the ICE adapter process when the game runs its own network: the client serves GPGNet to the game
 * itself and sends it the lobby server's messages (JoinGame, HostGame, ConnectToPeer, DisconnectFromPeer, IceMsg). The
 * game's messages go back through {@link IceAdapterCallbacks}, as the adapter process's do. The game runs the ICE links
 * to the other players, which connect to it as to an ICE adapter.
 *
 * <p>Once every player's game can take a crashed one back, the game says so with a RejoinOffer. If it then crashes, it
 * can be started again with {@link #returnArguments}: it connects to the same port and gets the messages that set up its
 * links a second time, as the lobby server sends them only once.
 */
@Component
@Lazy
@Slf4j
@RequiredArgsConstructor
class BuiltInNetworkProxy implements IceAdapterApi {

  private static final byte ARG_INT = 0;
  private static final byte ARG_STRING = 1;
  // CreateLobby: the lobby init mode (auto for matchmaker games), the game port (0: the game picks one) and the NAT
  // traversal provider, as the ICE adapter sends them.
  private static final int LOBBY_INIT_MODE_NORMAL = 0;
  private static final int LOBBY_INIT_MODE_AUTO = 1;
  private static final int ANY_GAME_PORT = 0;
  private static final int NAT_TRAVERSAL_PROVIDER = 1;
  // ConnectToPeer: whether this side offers the ICE connection.
  private static final int OFFER = 1;
  private static final int NO_OFFER = 0;
  // Far above any GPGNet message: a longer field, more arguments or a longer unfinished message means the stream is
  // not GPGNet, and the connection is closed instead of buffering it.
  private static final int MAX_FIELD_BYTES = 16 * 1024 * 1024;
  private static final int MAX_FRAME_BYTES = 16 * 1024 * 1024;
  private static final int MAX_ARGS = 1024;
  // Messages waiting for the game to read them. A lobby sends far fewer; a game that stops reading has its connection
  // closed instead of the client holding everything sent to it.
  static final int MAX_QUEUED_MESSAGES = 1024;
  // How long a match waits for a player in all, over every crash, when the game's offer doesn't say it.
  private static final Duration DEFAULT_RETURN_TIME = Duration.ofMinutes(5);
  private static final Pattern NUMBER = Pattern.compile("\\d{1,9}");
  private static final Pattern PLAYER_SOURCES = Pattern.compile("\\d{1,9}=\\d{1,9}(,\\d{1,9}=\\d{1,9})*");

  private final PlayerService playerService;
  private final ObjectMapper objectMapper;
  private final DataPrefs dataPrefs;

  private final Object lock = new Object();
  // Guarded by lock: set by start, cleared by quit. A connection or a port of an earlier start sees another one here.
  private Start currentStart;
  private volatile boolean forceRelay;
  private volatile boolean autoLobby;
  private volatile String iceServersJson = "[]";

  /** One start: its port, and the game's connection with the messages queued for it. */
  private static final class Start {
    // Guarded by lock: the messages for one connection of the game, a new queue for a game that comes back.
    private Sinks.Many<byte[]> toGame = newQueue();
    // Guarded by lock.
    private DisposableServer server;
    // Guarded by lock: whether the game has connected. Only that first connection is served.
    private boolean gameConnected;
    // Guarded by lock: the game's connection while it is open.
    private Connection gameConnection;
    // Guarded by lock: the JoinGame or ConnectToPeer of each peer by player id, in the order they came.
    private final Map<Integer, PeerMessage> peerMessages = new LinkedHashMap<>();
    // Guarded by lock: from the game's last RejoinOffer, its own command source and those of the players still in the
    // match by their id. Null while the game can't be taken back.
    private String ownSource;
    private Map<Integer, String> playerSources = Map.of();
    // Guarded by lock: how long the match waits for the player from now on, null without a limit, and since when
    // (System.nanoTime) the game is away from it, null while it plays.
    private Duration returnTimeLeft;
    private Long awaySince;
    // Guarded by lock: whether the next connection is a game that comes back to its match.
    private boolean returning;
    // Guarded by lock: why the last return failed, if another try may work, else null.
    private String returnRetryReason;

    /** Guarded by lock. A crash on the way back goes on with the same absence. */
    private void gameGone() {
      gameConnection = null;
      if (awaySince == null) {
        awaySince = System.nanoTime();
      }
    }

    private static Sinks.Many<byte[]> newQueue() {
      return Sinks.many().unicast().onBackpressureBuffer(new ArrayBlockingQueue<>(MAX_QUEUED_MESSAGES));
    }
  }

  private record PeerMessage(String command, byte[] frame) {}

  /** Opens the GPGNet port for the game and gives its number; the game's messages go to these callbacks. */
  CompletableFuture<Integer> start(int gameId, boolean forceRelay, IceAdapterCallbacks callbacks) {
    Start thisStart = new Start();
    synchronized (lock) {
      if (currentStart != null) {
        return CompletableFuture.failedFuture(new IllegalStateException("The built-in network is already started"));
      }
      currentStart = thisStart;
      this.forceRelay = forceRelay;
      // A game's TURN credentials are its own: until setIceServers gives this game's, the game gets none.
      iceServersJson = "[]";
    }
    return TcpServer.create()
                    .bindAddress(() -> new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                    .doOnUnbound(bound -> log.debug("Built-in network: GPGNet port {} closed", bound.port()))
                    .handle((inbound, outbound) -> serveGame(inbound, outbound, thisStart, callbacks))
                    .bind()
                    .map(bound -> {
                      boolean stopped;
                      synchronized (lock) {
                        stopped = currentStart != thisStart;
                        if (!stopped) {
                          thisStart.server = bound;
                        }
                      }
                      if (stopped) {
                        bound.dispose();
                        throw new IllegalStateException("The built-in network was stopped while its port opened");
                      }
                      log.info("Built-in network: GPGNet on port {} for game {}", bound.port(), gameId);
                      return bound.port();
                    })
                    .toFuture();
  }

  /**
   * The game runs its own peer links; with force relay it offers only relayed candidates. It offers a return after a
   * crash, lets the other players return, and keeps in its key file what proves that a returning game is this player's.
   * The saves of a match among players, which come with these switches, stay off.
   */
  List<String> gameArguments() {
    List<String> arguments = new ArrayList<>();
    arguments.add("/nativenet");
    if (forceRelay) {
      arguments.add("/nativenetrelay");
    }
    Path keyFile = dataPrefs.getBaseDataDirectory()
                            .resolve("rejoin-seat-%d.key".formatted(playerService.getCurrentPlayer().getId()));
    arguments.addAll(List.of("/rejoinoffer", "/rejoinkeyfile", keyFile.toAbsolutePath().toString(), "/con",
                             "net_PeerFeatures=1;net_RejoinAccept=1;net_SessionSave=0"));
    return arguments;
  }

  /** Whether the game made its offer, there is a player to return to, and the match still waits. */
  boolean canReturn() {
    synchronized (lock) {
      return currentStart != null && currentStart.ownSource != null && !returnPeers(currentStart).isEmpty()
             && !Duration.ZERO.equals(timeLeft(currentStart));
    }
  }

  /** The time of the game's offer, less the time it was away in every crash; empty if the match has no such limit. */
  Optional<Duration> returnTimeLeft() {
    synchronized (lock) {
      return Optional.ofNullable(currentStart).map(BuiltInNetworkProxy::timeLeft);
    }
  }

  /** The reason the game gave when its return failed in a way that another try may get past. */
  Optional<String> returnRetryReason() {
    synchronized (lock) {
      return Optional.ofNullable(currentStart).map(start -> start.returnRetryReason);
    }
  }

  /** Guarded by lock. Null without a limit. */
  private static Duration timeLeft(Start start) {
    if (start.awaySince == null || start.returnTimeLeft == null) {
      return start.returnTimeLeft;
    }
    Duration left = start.returnTimeLeft.minusNanos(System.nanoTime() - start.awaySince);
    return left.isNegative() ? Duration.ZERO : left;
  }

  /**
   * Lets the game connect a second time, and gives the arguments of the first start with the return:
   * {@code /rejoin <player id>=<source>,... <own source> <game port>}.
   */
  List<String> returnArguments() {
    synchronized (lock) {
      if (!canReturn()) {
        throw new IllegalStateException("There is no match to return to");
      }
      Start start = currentStart;
      if (start.gameConnection != null) {
        start.gameConnection.dispose();
        start.gameGone();
      }
      start.toGame.tryEmitComplete();
      start.toGame = Start.newQueue();
      start.gameConnected = false;
      start.returning = true;
      start.returnRetryReason = null;

      List<String> arguments = new ArrayList<>(gameArguments());
      arguments.addAll(List.of("/rejoin", returnPeers(start), start.ownSource, String.valueOf(ANY_GAME_PORT)));
      return arguments;
    }
  }

  /** Guarded by lock. The other players of the match with their command sources, as {@code /rejoin} takes them. */
  private static String returnPeers(Start start) {
    return start.playerSources.entrySet()
                              .stream()
                              .filter(player -> start.peerMessages.containsKey(player.getKey()))
                              .map(player -> player.getKey() + "=" + player.getValue())
                              .collect(Collectors.joining(","));
  }

  /** Closes the game's connection and the GPGNet port. */
  @Override
  public void quit() {
    Connection connection;
    DisposableServer openServer;
    synchronized (lock) {
      Start start = currentStart;
      if (start == null) {
        return;
      }
      currentStart = null;
      start.toGame.tryEmitComplete();
      connection = start.gameConnection;
      start.gameConnection = null;
      openServer = start.server;
      start.server = null;
    }
    if (connection != null) {
      connection.dispose();
    }
    if (openServer != null) {
      openServer.dispose();
    }
  }

  @Override
  public void hostGame(String mapName) {
    send("HostGame", mapName);
  }

  @Override
  public void joinGame(String remotePlayerLogin, int remotePlayerId) {
    sendPeerMessage(remotePlayerId, "JoinGame", remotePlayerLogin, remotePlayerId);
  }

  @Override
  public void connectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer) {
    sendPeerMessage(remotePlayerId, "ConnectToPeer", remotePlayerLogin, remotePlayerId, offer ? OFFER : NO_OFFER);
  }

  @Override
  public void disconnectFromPeer(int remotePlayerId) {
    synchronized (lock) {
      if (currentStart != null) {
        currentStart.peerMessages.remove(remotePlayerId);
      }
    }
    send("DisconnectFromPeer", remotePlayerId);
  }

  @Override
  public void setLobbyInitMode(String mode) {
    autoLobby = "auto".equals(mode);
  }

  @Override
  public void iceMsg(int remotePlayerId, Object message) {
    String text;
    try {
      text = iceMessageText(message);
    } catch (IllegalArgumentException e) {
      log.warn("Built-in network: dropping an ICE message from {} that can't be written", remotePlayerId, e);
      return;
    }
    send("IceMsg", remotePlayerId, text);
  }

  @Override
  public void sendToGpgNet(String header, List<Object> chunks) {
    send(header, chunks.toArray());
  }

  @Override
  public Map<String, Object> status() {
    synchronized (lock) {
      return Map.of("gpgnet", Map.of("connected", currentStart != null && currentStart.gameConnection != null));
    }
  }

  /** Without ICE servers the game can't connect to anyone, so a list that can't be written fails the caller. */
  @Override
  public void setIceServers(List<Map<String, Object>> iceServers) {
    try {
      iceServersJson = objectMapper.writeValueAsString(iceServers);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Unable to write the ICE server list", e);
    }
    send("IceServers", iceServersJson);
  }

  /**
   * The game's connection: the first one after {@link #start}, or after {@link #returnArguments} for a game that comes
   * back. Any later one is closed, so no other program on the machine can take the game's place.
   */
  private Publisher<Void> serveGame(NettyInbound inbound, NettyOutbound outbound, Start thisStart,
                                    IceAdapterCallbacks callbacks) {
    Connection connection = connectionOf(inbound);
    Sinks.Many<byte[]> toGame;
    synchronized (lock) {
      if (currentStart != thisStart || thisStart.gameConnected) {
        log.warn("Built-in network: refusing a GPGNet connection; the game is already connected or its start was stopped");
        return Mono.empty();
      }
      thisStart.gameConnected = true;
      thisStart.gameConnection = connection;
      toGame = thisStart.toGame;
      if (thisStart.returning) {
        thisStart.returning = false;
        sendMatchSetup(thisStart);
      }
    }
    connection.addHandlerLast("gpgnet", new GpgNetDecoder());

    Mono<Void> fromGame = inbound.receiveObject()
                                 .cast(GpgGameOutboundMessage.class)
                                 .doOnNext(message -> onMessageFromGame(message, callbacks))
                                 .doOnComplete(() -> log.info("Built-in network: the game closed GPGNet"))
                                 .doOnError(throwable -> log.warn("Built-in network: GPGNet failed", throwable))
                                 .onErrorComplete()
                                 .doFinally(_ -> {
                                   synchronized (lock) {
                                     if (thisStart.gameConnection == connection) {
                                       thisStart.gameGone();
                                     }
                                     toGame.tryEmitComplete();
                                   }
                                 })
                                 .then();

    return Mono.when(fromGame, outbound.sendByteArray(toGame.asFlux()).then());
  }

  /** Guarded by lock. A game that comes back reports no lobby states, so it gets everything as it connects. */
  private void sendMatchSetup(Start start) {
    log.info("Built-in network: the game connects to come back and gets its players again");
    sendLobbySetup();
    start.peerMessages.forEach((playerId, message) -> {
      if (start.playerSources.containsKey(playerId)) {
        emit(start, message.command(), message.frame());
      }
    });
  }

  /** The connection a handler serves; reactor-netty passes it to the callback at once. */
  private static Connection connectionOf(NettyInbound inbound) {
    AtomicReference<Connection> connection = new AtomicReference<>();
    inbound.withConnection(connection::set);
    return connection.get();
  }

  /** A failure here is logged, not passed on: it would end the game's GPGNet connection. */
  private void onMessageFromGame(GpgGameOutboundMessage message, IceAdapterCallbacks callbacks) {
    try {
      if ("RejoinOffer".equals(message.getCommand())) {
        // For the client alone: the lobby server doesn't know this message.
        onRejoinOffer(message.getArgs());
        return;
      }
      if ("RejoinFailed".equals(message.getCommand())) {
        // For the client alone too
        onRejoinFailed(message.getArgs());
        return;
      }
      if ("GameEnded".equals(message.getCommand())) {
        forgetRejoinOffer();
      }
      if ("GameState".equals(message.getCommand()) && message.getArgs().contains("Idle")) {
        sendLobbySetup();
      }
      // The game's IceMsg carries its JSON as text, as the Java adapter sends it, so it goes to the server unchanged.
      callbacks.onGpgNetMessageReceived(message.getCommand(), message.getArgs());
    } catch (RuntimeException e) {
      log.warn("Built-in network: unable to handle {} from the game", message.getCommand(), e);
    }
  }

  /**
   * The offer: the game's own command source, {@code <player id>=<source>,...} for every player, and the seconds the
   * match waits for this player in all: 0 without such a limit, five minutes if they are missing. The game makes a new
   * offer when a player has left for good, who is no longer in it, and when it plays again after a return, which ends
   * the absence. An offer that names this player alone closes the way back: nobody is left whose game could take them
   * back. The limit stays that of the first offer.
   */
  private void onRejoinOffer(List<Object> args) {
    String ownSource = args.isEmpty() ? "" : String.valueOf(args.getFirst());
    String players = args.size() < 2 ? "" : String.valueOf(args.get(1));
    String seconds = args.size() < 3 ? String.valueOf(DEFAULT_RETURN_TIME.toSeconds()) : String.valueOf(args.get(2));
    if (!NUMBER.matcher(ownSource).matches() || !PLAYER_SOURCES.matcher(players).matches() || !NUMBER.matcher(seconds)
                                                                                                     .matches()) {
      log.warn("Built-in network: ignoring a RejoinOffer that can't be read: {}", args);
      return;
    }
    Map<Integer, String> playerSources = new LinkedHashMap<>();
    for (String player : players.split(",")) {
      int equals = player.indexOf('=');
      playerSources.put(Integer.valueOf(player.substring(0, equals)), player.substring(equals + 1));
    }
    synchronized (lock) {
      if (currentStart != null) {
        boolean firstOffer = currentStart.ownSource == null;
        currentStart.ownSource = ownSource;
        currentStart.playerSources = playerSources;
        if (!firstOffer) {
          currentStart.returnTimeLeft = timeLeft(currentStart);
          currentStart.awaySince = null;
          log.info("Built-in network: a new offer for the players {}, time left {}", players,
                   currentStart.returnTimeLeft);
          return;
        }
        Duration limit = Duration.ofSeconds(Long.parseLong(seconds));
        currentStart.returnTimeLeft = limit.isZero() ? null : limit;
        log.info("Built-in network: the game can return after a crash, time limit {} s (0: none)", seconds);
      }
    }
  }

  /**
   * A game that couldn't get back into its match says so before it closes: 1 if that is for good or 0 if another try may
   * work, and the reason it shows the player. The time away goes on either way.
   */
  private void onRejoinFailed(List<Object> args) {
    String forGood = args.isEmpty() ? "" : String.valueOf(args.getFirst());
    String reason = args.size() < 2 ? "" : String.valueOf(args.get(1));
    log.info("Built-in network: the return failed, for good: {}, reason: {}", forGood, reason);
    if (!"0".equals(forGood)) {
      forgetRejoinOffer();
      return;
    }
    synchronized (lock) {
      if (currentStart != null) {
        currentStart.returnRetryReason = reason;
      }
    }
  }

  /** There is nothing to return to: the match is decided, or the others don't take this player back. */
  private void forgetRejoinOffer() {
    synchronized (lock) {
      if (currentStart != null) {
        currentStart.ownSource = null;
      }
    }
  }

  private void sendLobbySetup() {
    PlayerInfo player = playerService.getCurrentPlayer();
    int initMode = autoLobby ? LOBBY_INIT_MODE_AUTO : LOBBY_INIT_MODE_NORMAL;
    byte[] iceServers = encode("IceServers", iceServersJson);
    byte[] createLobby = encode("CreateLobby", initMode, ANY_GAME_PORT, player.getUsername(), player.getId(),
                                NAT_TRAVERSAL_PROVIDER);
    synchronized (lock) {
      if (currentStart != null && currentStart.gameConnection != null && emit(currentStart, "IceServers", iceServers)) {
        emit(currentStart, "CreateLobby", createLobby);
      }
    }
  }

  /** Sends what links the game to a peer, and keeps it for a game that comes back. */
  private void sendPeerMessage(int remotePlayerId, String command, Object... args) {
    synchronized (lock) {
      if (currentStart != null) {
        currentStart.peerMessages.put(remotePlayerId, new PeerMessage(command, encode(command, args)));
      }
      send(command, args);
    }
  }

  /** Sends to the game while it is connected; the lobby server sends nothing before the game reports its lobby. */
  private void send(String command, Object... args) {
    byte[] frame = encode(command, args);
    synchronized (lock) {
      if (currentStart != null && currentStart.gameConnection != null) {
        emit(currentStart, command, frame);
      }
    }
  }

  /**
   * Guarded by lock. Queues a message for the game and says whether it was queued; a game that hasn't read the last
   * {@link #MAX_QUEUED_MESSAGES} has its connection closed.
   */
  private boolean emit(Start start, String command, byte[] frame) {
    Sinks.EmitResult result = start.toGame.tryEmitNext(frame);
    if (result == Sinks.EmitResult.FAIL_OVERFLOW) {
      log.warn("Built-in network: the game hasn't read its last {} messages; closing GPGNet", MAX_QUEUED_MESSAGES);
      Connection notReading = start.gameConnection;
      start.gameConnection = null;
      notReading.dispose();
      return false;
    }
    if (result.isFailure()) {
      log.warn("Built-in network: unable to send {} to the game: {}", command, result);
      return false;
    }
    return true;
  }

  private String iceMessageText(Object record) {
    if (record instanceof String text) {
      return text;
    }
    try {
      return objectMapper.writeValueAsString(record);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Unable to write an ICE message", e);
    }
  }

  /** A GPGNet message: little-endian lengths and ints, each argument tagged as an int or a string. */
  private static byte[] encode(String command, Object... args) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    writeString(out, command);
    writeInt(out, args.length);
    for (Object arg : args) {
      if (arg instanceof Number number) {
        out.write(ARG_INT);
        writeInt(out, number.intValue());
      } else {
        out.write(ARG_STRING);
        writeString(out, String.valueOf(arg));
      }
    }
    return out.toByteArray();
  }

  private static void writeInt(ByteArrayOutputStream out, int value) {
    out.writeBytes(ByteBuffer.allocate(Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());
  }

  private static void writeString(ByteArrayOutputStream out, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    writeInt(out, bytes.length);
    out.writeBytes(bytes);
  }

  /** Cuts the game's byte stream into GPGNet messages; a message split across reads waits for the rest. */
  static final class GpgNetDecoder extends ByteToMessageDecoder {

    @Override
    protected void decode(ChannelHandlerContext context, ByteBuf in, List<Object> out) {
      if (frameEnd(in) < 0) {
        if (in.readableBytes() > MAX_FRAME_BYTES) {
          throw new CorruptedFrameException("Not a GPGNet message: " + in.readableBytes() + " bytes without its end");
        }
        return;
      }
      String command = readString(in);
      int argCount = in.readIntLE();
      List<Object> args = new ArrayList<>(argCount);
      for (int i = 0; i < argCount; i++) {
        args.add(in.readByte() == ARG_INT ? (Object) in.readIntLE() : readString(in));
      }
      out.add(new GpgGameOutboundMessage(command, args, MessageTarget.GAME));
    }

    /** Where the next whole message ends, or -1 while part of it has yet to arrive. */
    private static int frameEnd(ByteBuf in) {
      int end = in.writerIndex();
      int at = stringEnd(in, in.readerIndex(), end);
      if (at < 0 || end - at < Integer.BYTES) {
        return -1;
      }
      int argCount = in.getIntLE(at);
      if (argCount < 0 || argCount > MAX_ARGS) {
        throw new CorruptedFrameException("Not a GPGNet message: " + argCount + " arguments");
      }
      at += Integer.BYTES;
      for (int i = 0; i < argCount && at >= 0; i++) {
        if (at >= end) {
          return -1;
        }
        byte type = in.getByte(at);
        at = type == ARG_INT ? fixedEnd(at + 1, end) : stringEnd(in, at + 1, end);
      }
      return at;
    }

    private static int fixedEnd(int at, int end) {
      return end - at >= Integer.BYTES ? at + Integer.BYTES : -1;
    }

    private static int stringEnd(ByteBuf in, int at, int end) {
      if (end - at < Integer.BYTES) {
        return -1;
      }
      int length = checkedLength(in.getIntLE(at));
      long next = (long) at + Integer.BYTES + length;
      return next <= end ? (int) next : -1;
    }

    private static int checkedLength(int length) {
      if (length < 0 || length > MAX_FIELD_BYTES) {
        throw new CorruptedFrameException("Not a GPGNet message: length " + length);
      }
      return length;
    }

    private static String readString(ByteBuf in) {
      int length = in.readIntLE();
      String text = in.toString(in.readerIndex(), length, StandardCharsets.UTF_8);
      in.skipBytes(length);
      return text;
    }
  }
}
