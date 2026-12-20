package com.faforever.client.fa.relay.ice;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.player.PlayerService;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stands in for the ICE adapter process when the game runs its own network: the client serves GPGNet to the game
 * itself and sends it the lobby server's messages (JoinGame, HostGame, ConnectToPeer, DisconnectFromPeer, IceMsg). The
 * game's messages go back through {@link IceAdapterCallbacks}, as the adapter process's do. The game runs the ICE links
 * to the other players, which connect to it as to an ICE adapter.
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

  private final PlayerService playerService;
  private final ObjectMapper objectMapper;

  private final Object lock = new Object();
  // Guarded by lock: set by start, cleared by quit. A connection or a port of an earlier start sees another one here.
  private Start currentStart;
  private volatile boolean forceRelay;
  private volatile boolean autoLobby;
  private volatile String iceServersJson = "[]";

  /** One start: its port, and the game's connection with the messages queued for it. */
  private static final class Start {
    private final Sinks.Many<byte[]> toGame = Sinks.many().unicast()
                                                   .onBackpressureBuffer(new ArrayBlockingQueue<>(MAX_QUEUED_MESSAGES));
    // Guarded by lock.
    private DisposableServer server;
    // Guarded by lock: whether the game has connected. Only that first connection is served.
    private boolean gameConnected;
    // Guarded by lock: the game's connection while it is open.
    private Connection gameConnection;
  }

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

  /** The game runs its own peer links; with force relay it offers only relayed candidates. */
  List<String> gameArguments() {
    return forceRelay ? List.of("/nativenet", "/nativenetrelay") : List.of("/nativenet");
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
    send("JoinGame", remotePlayerLogin, remotePlayerId);
  }

  @Override
  public void connectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer) {
    send("ConnectToPeer", remotePlayerLogin, remotePlayerId, offer ? OFFER : NO_OFFER);
  }

  @Override
  public void disconnectFromPeer(int remotePlayerId) {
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
   * The game's connection: the first one after {@link #start}. Any later one is closed, so no other program on the
   * machine can take the game's place.
   */
  private Publisher<Void> serveGame(NettyInbound inbound, NettyOutbound outbound, Start thisStart,
                                    IceAdapterCallbacks callbacks) {
    Connection connection = connectionOf(inbound);
    synchronized (lock) {
      if (currentStart != thisStart || thisStart.gameConnected) {
        log.warn("Built-in network: refusing a GPGNet connection; the game is already connected or its start was stopped");
        return Mono.empty();
      }
      thisStart.gameConnected = true;
      thisStart.gameConnection = connection;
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
                                     thisStart.gameConnection = null;
                                     thisStart.toGame.tryEmitComplete();
                                   }
                                 })
                                 .then();

    return Mono.when(fromGame, outbound.sendByteArray(thisStart.toGame.asFlux()).then());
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
      if ("GameState".equals(message.getCommand()) && message.getArgs().contains("Idle")) {
        sendLobbySetup();
      }
      // The game's IceMsg carries its JSON as text, as the Java adapter sends it, so it goes to the server unchanged.
      callbacks.onGpgNetMessageReceived(message.getCommand(), message.getArgs());
    } catch (RuntimeException e) {
      log.warn("Built-in network: unable to handle {} from the game", message.getCommand(), e);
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
