package com.faforever.client.preferences;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsPosix;
import com.faforever.client.test.ServiceTest;
import com.faforever.client.update.ClientConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Spy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;

public class PreferencesServiceTest extends ServiceTest {

  private static final InetAddress LOOPBACK_ADDRESS = InetAddress.ofLiteral("127.0.0.1");
  private static final String CONFIG = """
      {"endpoints": [{"name": "Main", "api": {"url": "https://api.faforever.com"}}],
       "regions": [{"id": "kz", "name": "Kazakhstan"}, {"id": "by"}]}""";

  private PreferencesService instance;
  private HttpServer configServer;
  private ServerSocket silentServer;

  @Spy
  private OperatingSystem operatingSystem = new OsPosix();
  @Spy
  private ClientProperties clientProperties;
  @Spy
  private Preferences preferences;

  @BeforeEach
  public void setUp() throws Exception {
    instance = new PreferencesService(clientProperties, preferences, new ObjectMapper());
  }

  @AfterEach
  public void tearDown() throws Exception {
    if (configServer != null) {
      configServer.stop(0);
    }
    if (silentServer != null) {
      silentServer.close();
    }
  }

  @Test
  public void testSavedRegionIsTakenBeforeAnythingIsRead() {
    preferences.getLogin().setRegion("ru");
    clientProperties.getApi().setBaseUrl("https://api.faforever.com");

    new PreferencesService(clientProperties, preferences, new ObjectMapper());

    assertEquals("https://api.ru.faforever.com", clientProperties.getApi().getBaseUrl());
  }

  @Test
  public void testRemotePreferencesReadFromTheFirstAddress() throws Exception {
    useConfigAddresses(startConfigServer(), unusedAddress());

    ClientConfiguration configuration = instance.getRemotePreferencesAsync().get(10, TimeUnit.SECONDS);

    assertEquals("Main", configuration.getEndpoints().getFirst().getName());
    assertEquals(List.of(new ServerRegion("kz", "Kazakhstan"), new ServerRegion("by", "by")), configuration.getRegions());
  }

  @Test
  public void testRemotePreferencesAreReadOnceForTwoAtTheSameTime() throws Exception {
    useConfigAddresses(startConfigServer());

    CompletableFuture<ClientConfiguration> first = instance.getRemotePreferencesAsync();
    CompletableFuture<ClientConfiguration> second = instance.getRemotePreferencesAsync();

    assertSame(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
  }

  @Test
  public void testRemotePreferencesFallBackWhenTheFirstAddressRefuses() throws Exception {
    useConfigAddresses(unusedAddress(), startConfigServer());

    ClientConfiguration configuration = instance.getRemotePreferencesAsync().get(10, TimeUnit.SECONDS);

    assertEquals("https://api.faforever.com", configuration.getEndpoints().getFirst().getApi().getUrl());
  }

  @Test
  public void testRemotePreferencesFallBackWhenTheFirstAddressStalls() throws Exception {
    // Accepts the connection and never answers, like a connection that is cut off after it was opened.
    silentServer = new ServerSocket(0, 1, LOOPBACK_ADDRESS);
    clientProperties.setClientConfigReadTimeout(Duration.ofMillis(300));
    useConfigAddresses(address(silentServer.getLocalPort()), startConfigServer());

    ClientConfiguration configuration = instance.getRemotePreferencesAsync().get(10, TimeUnit.SECONDS);

    assertEquals("Main", configuration.getEndpoints().getFirst().getName());
  }

  @Test
  public void testRemotePreferencesFailWhenNoAddressAnswers() throws Exception {
    useConfigAddresses(unusedAddress(), unusedAddress());

    CompletionException exception = assertThrows(CompletionException.class,
                                                 () -> instance.getRemotePreferencesAsync().join());

    assertInstanceOf(IOException.class, exception.getCause());
    assertEquals(1, exception.getCause().getSuppressed().length);
  }

  /** The addresses of the client config in the regions, in the order they are tried. */
  private void useConfigAddresses(String... addresses) {
    String usualAddress = "https://content.faforever.com/dfc-config.json";
    clientProperties.setClientConfigUrl(usualAddress);
    doReturn(new LinkedHashSet<>(List.of(addresses))).when(clientProperties).inEveryRegion(usualAddress);
  }

  private String startConfigServer() throws IOException {
    configServer = HttpServer.create(new InetSocketAddress(LOOPBACK_ADDRESS, 0), 0);
    configServer.createContext("/", exchange -> {
      byte[] body = CONFIG.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    configServer.start();
    return address(configServer.getAddress().getPort());
  }

  /**
   * An address nothing listens on: the port is taken from the system and released again.
   */
  private static String unusedAddress() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, LOOPBACK_ADDRESS)) {
      return address(socket.getLocalPort());
    }
  }

  private static String address(int port) {
    return "http://" + LOOPBACK_ADDRESS.getHostAddress() + ":" + port + "/dfc-config.json";
  }

//  @Test
//  public void testPreferencesSerializable() throws Exception {
//    Preferences preferences = PreferencesBuilder.create().defaultValues().get();
//    assertDoesNotThrow(() -> objectMapper.readValue(objectMapper.writeValueAsString(preferences), Preferences.class));
//  }

  @Test
  public void testIsVaultBasePathInvalidForAscii() {
    preferences.getForgedAlliance().setVaultBaseDirectory(Path.of("C:\\User\\test"));
    assertFalse(instance.isVaultBasePathInvalidForAscii());

    preferences.getForgedAlliance().setVaultBaseDirectory(Path.of("C:\\Юзер\\test"));
    assertTrue(instance.isVaultBasePathInvalidForAscii());
  }
}
