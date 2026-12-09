package com.faforever.client.fa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The client's side of the rebuilt engine's handoff, against a stand-in game on 127.0.0.1. */
public class RebuiltEngineHandoffTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  /** A stand-in game: connects to the handoff from the game's arguments, writes and reads lines. */
  private static final class FakeGame implements AutoCloseable {
    final Socket socket;
    final BufferedReader in;
    final OutputStream out;

    FakeGame(List<String> arguments) throws Exception {
      String address = arguments.get(1);
      socket = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(address.substring(address.indexOf(':') + 1)));
      socket.setSoTimeout(5000);
      in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
      out = socket.getOutputStream();
    }

    void send(String line) throws Exception {
      out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
      out.flush();
    }

    JsonNode read() throws Exception {
      String line = in.readLine();
      return line == null ? null : JSON.readTree(line);
    }

    @Override
    public void close() throws Exception {
      socket.close();
    }
  }

  @Test
  public void theGameGetsTheTokenAndIntentAfterItsHelloWithTheNonce() throws Exception {
    AtomicInteger tokens = new AtomicInteger();
    List<String> states = new CopyOnWriteArrayList<>();
    try (RebuiltEngineHandoff handoff = new RebuiltEngineHandoff(RebuiltEngineHandoff.join(25001, "pw"),
                                                                 () -> "TOKEN" + tokens.incrementAndGet(),
                                                                 (state, detail) -> states.add(state + ":" + detail))) {
      List<String> arguments = handoff.gameArguments();
      assertEquals("/scfahandoff", arguments.get(0));
      assertTrue(arguments.get(1).startsWith("127.0.0.1:"));
      String nonce = arguments.get(2);
      assertEquals(32, nonce.length());

      try (FakeGame game = new FakeGame(arguments)) {
        game.send("{\"hello\":1,\"nonce\":\"" + nonce + "\",\"version\":\"2026.12.004\"}");
        JsonNode welcome = game.read();
        assertEquals("TOKEN1", welcome.path("token").asText());
        assertEquals("join", welcome.path("intent").path("kind").asText());
        assertEquals("25001", welcome.path("intent").path("game").asText());
        assertEquals("pw", welcome.path("intent").path("password").asText());

        game.send("{\"want\":\"token\"}");
        assertEquals("TOKEN2", game.read().path("token").asText());

        game.send("{\"state\":\"lobby\",\"detail\":\"25001\"}");
        game.send("{\"state\":\"ended\"}");
        long until = System.currentTimeMillis() + 5000;
        while (states.size() < 2 && System.currentTimeMillis() < until) {
          Thread.sleep(10);
        }
      }
    }
    assertEquals(List.of("lobby:25001", "ended:"), states);
  }

  @Test
  public void aConnectionWithoutTheNonceIsRefusedAndGetsNoToken() throws Exception {
    AtomicInteger tokens = new AtomicInteger();
    try (RebuiltEngineHandoff handoff = new RebuiltEngineHandoff(RebuiltEngineHandoff.queue(List.of("ladder1v1")),
                                                                 () -> "TOKEN" + tokens.incrementAndGet(),
                                                                 (state, detail) -> {})) {
      try (FakeGame game = new FakeGame(handoff.gameArguments())) {
        game.send("{\"hello\":1,\"nonce\":\"not-the-nonce\"}");
        JsonNode answer = game.read();
        assertFalse(answer.has("token"));
        assertTrue(answer.has("refused"));
        assertNull(game.read()); // closed
      }
    }
    assertEquals(0, tokens.get());
  }

  @Test
  public void theIntentsCarryWhatTheEngineReads() {
    assertEquals("queue", RebuiltEngineHandoff.queue(List.of("ladder1v1", "tmm2v2")).get("kind"));
    assertEquals(List.of("ladder1v1", "tmm2v2"), RebuiltEngineHandoff.queue(List.of("ladder1v1", "tmm2v2")).get("queues"));
    var host = RebuiltEngineHandoff.host("1v1", "scmp_009", "faf", null, "friends", 800, null, true);
    assertEquals("host", host.get("kind"));
    assertEquals("scmp_009", host.get("map"));
    assertEquals("", host.get("password"));
    assertEquals("friends", host.get("visibility"));
    assertEquals(800, host.get("rating_min"));
    assertFalse(host.containsKey("rating_max"));
    assertEquals(true, host.get("enforce_rating"));
  }
}
