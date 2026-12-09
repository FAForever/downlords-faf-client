package com.faforever.client.fa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Hands a game to the rebuilt engine instead of running its lobby: the engine has no GPGNet. The client listens on
 * 127.0.0.1, starts the exe with {@link #gameArguments()}, and on the game's hello (with the one-time nonce) gives it
 * the player's access token and what to play; the game signs in to the lobby server itself and runs the lobby and
 * every peer link. One JSON object per line both ways; see the engine's docs/LAUNCHER_HANDOFF.md.
 */
@Slf4j
public final class RebuiltEngineHandoff implements AutoCloseable {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int ACCEPT_TIMEOUT_MILLIS = 120_000;

  private final ServerSocket server;
  private final String nonce;
  private final Map<String, Object> intent;
  private final Supplier<String> tokens;
  private final BiConsumer<String, String> onState;
  private final Thread thread;
  private volatile Socket game;

  /**
   * @param intent  what the game plays: {@link #join}, {@link #host} or {@link #queue}
   * @param tokens  the player's current access token, asked again when the game wants a fresh one
   * @param onState each state the game reports and its detail ({@code signed_in}, {@code lobby}, {@code failed}, ...)
   */
  public RebuiltEngineHandoff(Map<String, Object> intent, Supplier<String> tokens, BiConsumer<String, String> onState)
      throws IOException {
    this.intent = Map.copyOf(intent);
    this.tokens = tokens;
    this.onState = onState;
    byte[] bytes = new byte[16];
    new SecureRandom().nextBytes(bytes);
    nonce = HexFormat.of().formatHex(bytes);
    server = new ServerSocket();
    server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1);
    server.setSoTimeout(ACCEPT_TIMEOUT_MILLIS);
    thread = new Thread(this::serve, "rebuilt-engine-handoff");
    thread.setDaemon(true);
    thread.start();
  }

  public static Map<String, Object> join(int gameId, String password) {
    Map<String, Object> intent = new LinkedHashMap<>();
    intent.put("kind", "join");
    intent.put("game", String.valueOf(gameId));
    intent.put("password", password == null ? "" : password);
    return intent;
  }

  public static Map<String, Object> host(String title, String map, String featuredMod, String password,
                                         String visibility, Integer ratingMin, Integer ratingMax,
                                         Boolean enforceRating) {
    Map<String, Object> intent = new LinkedHashMap<>();
    intent.put("kind", "host");
    intent.put("title", title);
    intent.put("map", map);
    intent.put("mod", featuredMod == null ? "" : featuredMod);
    intent.put("password", password == null ? "" : password);
    intent.put("visibility", visibility == null ? "public" : visibility);
    if (ratingMin != null) {
      intent.put("rating_min", ratingMin);
    }
    if (ratingMax != null) {
      intent.put("rating_max", ratingMax);
    }
    intent.put("enforce_rating", Boolean.TRUE.equals(enforceRating));
    return intent;
  }

  public static Map<String, Object> queue(List<String> queues) {
    return Map.of("kind", "queue", "queues", List.copyOf(queues));
  }

  /** What the game's command line gets: {@code /scfahandoff 127.0.0.1:<port> <nonce>}. */
  public List<String> gameArguments() {
    return List.of("/scfahandoff", "127.0.0.1:" + server.getLocalPort(), nonce);
  }

  private void serve() {
    try (Socket accepted = server.accept()) {
      game = accepted;
      if (!accepted.getInetAddress().isLoopbackAddress()) {
        log.warn("The rebuilt engine's handoff took a connection from {}; closing it", accepted.getInetAddress());
        return;
      }
      server.close(); // one game per handoff
      BufferedReader in = new BufferedReader(new InputStreamReader(accepted.getInputStream(), StandardCharsets.UTF_8));
      OutputStream out = accepted.getOutputStream();
      boolean welcomed = false;
      for (String line = in.readLine(); line != null; line = in.readLine()) {
        JsonNode message;
        try {
          message = JSON.readTree(line);
        } catch (IOException e) {
          log.warn("The rebuilt engine sent a line that isn't JSON; closing the handoff");
          return;
        }
        if (!welcomed) {
          if (!message.has("hello") || !nonce.equals(message.path("nonce").asText())) {
            send(out, Map.of("refused", "this game wasn't started by the client"));
            log.warn("The rebuilt engine's handoff: a connection without the game's nonce; refused");
            return;
          }
          log.info("The rebuilt engine {} took the handoff", message.path("version").asText());
          send(out, Map.of("token", tokens.get(), "intent", intent));
          welcomed = true;
        } else if ("token".equals(message.path("want").asText())) {
          send(out, Map.of("token", tokens.get()));
        } else if (message.has("state")) {
          String state = message.path("state").asText();
          String detail = message.path("detail").asText("");
          log.info("The rebuilt engine's game: {}{}", state, detail.isEmpty() ? "" : " (" + detail + ")");
          onState.accept(state, detail);
        }
      }
    } catch (SocketTimeoutException e) {
      log.warn("The rebuilt engine didn't connect to its handoff in {} s", ACCEPT_TIMEOUT_MILLIS / 1000);
      onState.accept("failed", "the game didn't take the handoff");
    } catch (IOException e) {
      if (!server.isClosed() || game != null) {
        log.info("The rebuilt engine's handoff closed: {}", e.getMessage());
      }
    }
  }

  private static void send(OutputStream out, Map<String, Object> message) throws IOException {
    out.write((JSON.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
  }

  @Override
  public void close() {
    try {
      server.close();
      Socket connected = game;
      if (connected != null) {
        connected.close();
      }
    } catch (IOException e) {
      log.debug("Closing the rebuilt engine's handoff", e);
    }
  }
}
