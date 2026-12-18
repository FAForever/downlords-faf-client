package com.faforever.client.fa.relay.ice;

import com.faforever.client.domain.server.PlayerInfo;
import com.faforever.client.fa.GameFullNotifier;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.player.PlayerService;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GameType;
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
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The game's own network: no adapter process. The client serves GPGNet to the game itself and passes the lobby server's
 * game messages (JoinGame, HostGame, ConnectToPeer, DisconnectFromPeer, IceMsg) to it, and the game's messages to the
 * lobby server, over the client's own lobby connection. The game runs the ICE links to the other players, which connect
 * to it as to an ICE adapter.
 */
@Component
@Lazy
@Slf4j
@RequiredArgsConstructor
public class NativeIceAdapter implements IceAdapter {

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
  private final FafServerAccessor fafServerAccessor;
  private final IceServerMapper iceServerMapper;
  private final ObjectMapper objectMapper;
  @Lazy
  private final GameFullNotifier gameFullNotifier;

  private final Object sendLock = new Object();
  // Counts start and stop calls, so each start has its own value: a port bound or a connection made for an earlier
  // one is closed, not used.
  private final AtomicInteger generation = new AtomicInteger();
  // Guarded by sendLock: whether the game of the current start has connected. Only that first connection is served.
  private boolean gameConnected;
  private volatile boolean active;
  private volatile boolean forceRelay;
  private volatile String iceServersJson = "[]";
  private volatile DisposableServer server;
  private volatile Connection gameConnection;
  private volatile GameType gameType;
  private Sinks.Many<byte[]> toGame;

  @Override
  public void setGameType(GameType gameType) {
    this.gameType = gameType;
  }

  @Override
  public void joinGame(String remotePlayerLogin, int remotePlayerId) {
    send("JoinGame", remotePlayerLogin, remotePlayerId);
  }

  @Override
  public void hostGame(String mapName) {
    send("HostGame", mapName);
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
  public void iceMsg(int remotePlayerId, Object message) {
    String text;
    try {
      text = iceMessageText(message);
    } catch (IllegalArgumentException e) {
      log.warn("Native network: dropping an ICE message from {} that can't be written", remotePlayerId, e);
      return;
    }
    send("IceMsg", remotePlayerId, text);
  }

  /** The game runs its own peer links; with force relay it offers only relayed candidates. */
  @Override
  public List<String> gameArguments() {
    return forceRelay ? List.of("/nativenet", "/nativenetrelay") : List.of("/nativenet");
  }

  @Override
  public void onIceAdapterStateChanged(String newState) {
    // The game has no adapter state to report; its link states are in the game log.
  }

  @Override
  public void onGpgGameMessage(GpgGameOutboundMessage message) {
    if ("GameFull".equals(message.getCommand())) {
      gameFullNotifier.onGameFull();
      return;
    }
    // The game's IceMsg carries its JSON as text, as the Java adapter sends it, so it goes to the server unchanged.
    fafServerAccessor.sendGpgMessage(message);
  }

  @Override
  public CompletableFuture<Integer> start(int gameId, boolean forceRelay) {
    stop();
    int startGeneration;
    synchronized (sendLock) {
      startGeneration = generation.incrementAndGet();
      this.forceRelay = forceRelay;
      // A game's TURN credentials are its own: until setIceServers gives this game's, the game gets none.
      iceServersJson = "[]";
      gameConnected = false;
      active = true;
    }
    return TcpServer.create()
                    .bindAddress(() -> new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                    .doOnBound(bound -> {
                      DisposableServer replaced;
                      synchronized (sendLock) {
                        if (startGeneration != generation.get()) {
                          replaced = bound;
                        } else {
                          replaced = server;
                          server = bound;
                          log.info("Native network: GPGNet on port {} for game {}", bound.port(), gameId);
                        }
                      }
                      if (replaced != null) {
                        log.debug("Native network: closing GPGNet port {}, opened for a start that was stopped", replaced.port());
                        replaced.dispose();
                      }
                    })
                    .doOnUnbound(bound -> log.debug("Native network: GPGNet port {} closed", bound.port()))
                    .handle((inbound, outbound) -> serveGame(inbound, outbound, startGeneration))
                    .bind()
                    .flatMap(bound -> startGeneration == generation.get()
                        ? Mono.just(bound.port())
                        : Mono.error(new StoppedWhileOpeningException(gameId, bound.port())))
                    .toFuture();
  }

  /** The start was stopped, or replaced by another one, while its port opened; that port is closed again. */
  static final class StoppedWhileOpeningException extends CancellationException {
    final int port;

    StoppedWhileOpeningException(int gameId, int port) {
      super("Native network for game " + gameId + " was stopped while its GPGNet port opened");
      this.port = port;
    }
  }

  @Override
  public void stop() {
    Connection connection;
    DisposableServer openServer;
    synchronized (sendLock) {
      generation.incrementAndGet();
      active = false;
      if (toGame != null) {
        toGame.tryEmitComplete();
        toGame = null;
      }
      connection = gameConnection;
      gameConnection = null;
      openServer = server;
      server = null;
    }
    if (connection != null) {
      connection.dispose();
    }
    if (openServer != null) {
      openServer.dispose();
    }
  }

  @Override
  public void setIceServers(Collection<CoturnServer> coturnServers) {
    try {
      iceServersJson = objectMapper.writeValueAsString(iceServerMapper.map(coturnServers));
    } catch (JsonProcessingException e) {
      log.warn("Unable to write the ICE server list", e);
      iceServersJson = "[]";
      return;
    }
    send("IceServers", iceServersJson);
  }

  /**
   * The game's connection: the first one after {@link #start}. Any later one, or one for a stopped start, is closed, so
   * no other program on the machine can take the game's place.
   */
  private Publisher<Void> serveGame(NettyInbound inbound, NettyOutbound outbound, int startGeneration) {
    Sinks.Many<byte[]> toThisGame = Sinks.many().unicast().onBackpressureBuffer(new ArrayBlockingQueue<>(MAX_QUEUED_MESSAGES));
    synchronized (sendLock) {
      if (startGeneration != generation.get() || gameConnected) {
        log.warn("Native network: refusing another GPGNet connection; the game is already connected");
        return Mono.empty();
      }
      gameConnected = true;
      toGame = toThisGame;
    }

    Mono<Void> fromGame = inbound.withConnection(connection -> {
                                   boolean stopped;
                                   synchronized (sendLock) {
                                     // Also closed when its messages overflowed before the connection was known here.
                                     stopped = startGeneration != generation.get() || !Objects.equals(toGame, toThisGame);
                                     if (!stopped) {
                                       gameConnection = connection;
                                     }
                                   }
                                   if (stopped) {
                                     connection.dispose();
                                     return;
                                   }
                                   connection.addHandlerLast("gpgnet", new GpgNetDecoder());
                                 })
                                 .receiveObject()
                                 .cast(GpgGameOutboundMessage.class)
                                 .doOnNext(this::onMessageFromGame)
                                 .doOnComplete(() -> log.info("Native network: the game closed GPGNet"))
                                 .doOnError(throwable -> {
                                   if (active) {
                                     log.warn("Native network: GPGNet failed", throwable);
                                   }
                                 })
                                 .onErrorComplete()
                                 .doFinally(_ -> {
                                   synchronized (sendLock) {
                                     if (Objects.equals(toGame, toThisGame)) {
                                       toGame = null;
                                     }
                                   }
                                   toThisGame.tryEmitComplete();
                                 })
                                 .then();

    return Mono.when(fromGame, outbound.sendByteArray(toThisGame.asFlux()).then());
  }

  private void onMessageFromGame(GpgGameOutboundMessage message) {
    log.debug("Message from game: '{}' '{}'", message.getCommand(), message.getArgs());
    if ("GameState".equals(message.getCommand()) && message.getArgs().contains("Idle")) {
      sendLobbySetup();
    }
    onGpgGameMessage(message);
  }

  private void sendLobbySetup() {
    PlayerInfo player = playerService.getCurrentPlayer();
    send("IceServers", iceServersJson);
    int initMode = gameType == GameType.MATCHMAKER ? LOBBY_INIT_MODE_AUTO : LOBBY_INIT_MODE_NORMAL;
    send("CreateLobby", initMode, ANY_GAME_PORT, player.getUsername(), player.getId(), NAT_TRAVERSAL_PROVIDER);
  }

  private void send(String command, Object... args) {
    byte[] frame = encode(command, args);
    Connection notReading = null;
    synchronized (sendLock) {
      if (!active || toGame == null) {
        return;
      }
      Sinks.EmitResult result = toGame.tryEmitNext(frame);
      if (result == Sinks.EmitResult.FAIL_OVERFLOW) {
        log.warn("Native network: the game hasn't read its last {} messages; closing GPGNet", MAX_QUEUED_MESSAGES);
        toGame = null;
        notReading = gameConnection;
        gameConnection = null;
      } else if (result.isFailure()) {
        log.warn("Native network: unable to send {} to the game: {}", command, result);
      }
    }
    if (notReading != null) {
      notReading.dispose();
    }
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
