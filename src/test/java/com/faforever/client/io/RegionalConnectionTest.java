package com.faforever.client.io;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.test.ServiceTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

public class RegionalConnectionTest extends ServiceTest {

  @Mock
  private ClientProperties clientProperties;

  private MockWebServer usualServer;
  private MockWebServer relay;

  @BeforeEach
  public void setUp() throws Exception {
    usualServer = new MockWebServer();
    usualServer.start();
    relay = new MockWebServer();
    relay.start();
    lenient().when(clientProperties.inRegion(any(URL.class))).thenAnswer(invocation -> {
      URL url = invocation.getArgument(0);
      if (clientProperties.getRegion() == ServerRegion.DEFAULT || url.getPort() != usualServer.getPort()) {
        return url;
      }
      return relay.url(url.getFile()).url();
    });
  }

  @AfterEach
  public void tearDown() throws Exception {
    usualServer.shutdown();
    relay.shutdown();
  }

  private void region(ServerRegion region) {
    lenient().when(clientProperties.getRegion()).thenReturn(region);
  }

  private MockResponse redirectTo(String location) {
    return new MockResponse().setResponseCode(302).setHeader("Location", location);
  }

  private String read(URLConnection connection) throws IOException {
    try (InputStream inputStream = connection.getInputStream()) {
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  public void testEveryRedirectStaysInTheRegion() throws Exception {
    region(ServerRegion.RUSSIA);
    relay.enqueue(redirectTo(usualServer.url("/game/1/replay").toString()));
    relay.enqueue(redirectTo("/replays/1.fafreplay"));
    relay.enqueue(new MockResponse().setBody("replay"));

    URLConnection connection = RegionalConnection.open(usualServer.url("/1").url(), clientProperties,
                                                       c -> c.setRequestProperty("Verify", "token"));

    assertEquals("replay", read(connection));
    assertEquals(6, connection.getContentLength());
    assertEquals(0, usualServer.getRequestCount());
    for (String path : new String[]{"/1", "/game/1/replay", "/replays/1.fafreplay"}) {
      var request = relay.takeRequest();
      assertEquals(path, request.getPath());
      assertEquals("token", request.getHeader("Verify"));
    }
  }

  @Test
  public void testUsualAddressesAreFollowedAsGiven() throws Exception {
    region(ServerRegion.DEFAULT);
    usualServer.enqueue(redirectTo(usualServer.url("/b").toString()));
    usualServer.enqueue(new MockResponse().setBody("file"));

    assertEquals("file", read(RegionalConnection.open(usualServer.url("/a").url(), clientProperties)));
    assertEquals(0, relay.getRequestCount());
  }

  @Test
  public void testEndlessRedirectsAndOtherProtocolsAreRefused() {
    region(ServerRegion.RUSSIA);
    for (int i = 0; i < 21; i++) {
      relay.enqueue(redirectTo("/again"));
    }
    assertThrows(ProtocolException.class,
                 () -> RegionalConnection.open(usualServer.url("/again").url(), clientProperties));

    relay.enqueue(redirectTo("file:/etc/hosts"));
    assertThrows(ProtocolException.class,
                 () -> RegionalConnection.open(usualServer.url("/file").url(), clientProperties));
  }

  @Test
  public void testLocalFileOpens() throws Exception {
    region(ServerRegion.RUSSIA);
    URL file = URI.create(getClass().getResource("/io/sample-file.txt").toString()).toURL();
    assertEquals("Some content", read(RegionalConnection.open(file, clientProperties)));
  }
}
