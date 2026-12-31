package com.faforever.client.config;

import com.faforever.client.update.ClientConfiguration.OAuthEndpoint;
import com.faforever.client.update.ClientConfiguration.ServerEndpoints;
import com.faforever.client.update.ClientConfiguration.SocketEndpoint;
import com.faforever.client.update.ClientConfiguration.UrlEndpoint;
import com.faforever.client.mapstruct.UrlMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ClientPropertiesTest {

  private ClientProperties instance;

  @BeforeEach
  public void setUp() {
    instance = new ClientProperties();
    instance.setRegions(List.of(new ServerRegion("ru", "Russia")));
    instance.getVault().setBaseUrl("https://content.faforever.com");
    instance.getVault().setMapDownloadUrlFormat("https://content.faforever.com/maps/%s.zip");
    instance.getVault().setMapPreviewUrlFormat("https://content.faforever.com/maps/previews/%s/%s.png");
    instance.getVault().setReplayDownloadUrlFormat("https://replay.faforever.com/%s");
    instance.getForgedAlliance().setExeUrl("https://content.faforever.com/faf/ForgedAlliance.exe");
    instance.getWebsite().setBaseUrl("https://www.faforever.com");
    instance.getWebsite().setNewsHubUrl("https://www.faforever.com/newshub");
    instance.getLinks().put("linksRules", "https://www.faforever.com/rules");
    instance.getLinks().put("twitch", "https://twitch.tv/faflive");
    instance.getIceAdapter().setDownloadUrlFormats(
        List.of("https://downloads.faforever.com/ice-adapter/%1$s.jar", "https://github.com/FAForever/%1$s.jar"));
    instance.getJuiceIceAdapter().setWindowsDownloadUrlFormats(List.of("https://downloads.faforever.com/juice/%1$s.exe"));
    instance.getJuiceIceAdapter().setLinuxDownloadUrlFormats(List.of("https://downloads.faforever.com/juice/%1$s"));
  }

  @Test
  public void testRegionMovesEveryAddressAndBack() {
    instance.updateFromEndpoint(endpoint("faforever.com"));

    instance.selectRegion("ru");
    assertAddresses("ru.faforever.com", "ru.faforever.com");

    instance.selectRegion("");
    assertAddresses("faforever.com", "faforever.com");
  }

  @Test
  public void testServerSelectedLaterIsReachedTheSameWay() {
    instance.selectRegion("ru");
    assertEquals("https://content.ru.faforever.com/maps/%s.zip", instance.getVault().getMapDownloadUrlFormat());

    instance.updateFromEndpoint(endpoint("faforever.com"));
    assertAddresses("ru.faforever.com", "ru.faforever.com");

    instance.updateFromEndpoint(endpoint("faforever.xyz"));
    assertAddresses("ru.faforever.xyz", "ru.faforever.com");
  }

  @Test
  public void testUrlsFafGaveAreOpenedInTheRegion() throws Exception {
    URL map = URI.create("https://content.faforever.com/maps/a.v0001.zip").toURL();
    URL file = URI.create("file:/C:/maps/a.zip").toURL();
    // The way the URLs from the database are made: as text, with the spaces that are in it
    URL withSpace = Mappers.getMapper(UrlMapper.class).map("https://content.faforever.com/faf/avatars/a b.png");
    URL encoded = URI.create("https://content.faforever.com/faf/avatars/a%20b.png").toURL();
    instance.selectRegion("ru");

    assertEquals("https://content.ru.faforever.com/maps/a.v0001.zip", instance.inRegion(map).toExternalForm());
    assertEquals(file, instance.inRegion(file));
    String russianAvatar = "https://content.ru.faforever.com/faf/avatars/a%20b.png";
    assertEquals(russianAvatar, instance.inRegion(withSpace).toExternalForm());
    assertEquals(russianAvatar, instance.inRegion(encoded).toExternalForm());
  }

  @ParameterizedTest
  @CsvSource({
      "a[1].png, a%5B1%5D.png",
      "a%5B1%5D.png, a%5B1%5D.png",
      "a {b}|c.png, a%20%7Bb%7D%7Cc.png",
      "100%.png, 100%25.png",
      "\u00fc.png, %C3%BC.png",
      "a.png?size=1&x=%20#top, a.png?size=1&x=%20#top",
  })
  public void testUrlsWithCharactersAUriDoesNotTakeAreOpenedInTheRegion(
      String name, String encodedName
  ) throws Exception {
    URL url = Mappers.getMapper(UrlMapper.class).map("https://content.faforever.com/faf/avatars/" + name);
    instance.selectRegion("ru");

    assertEquals("https://content.ru.faforever.com/faf/avatars/" + encodedName, instance.inRegion(url).toExternalForm());
  }

  @Test
  public void testEveryRegionStartsWithTheSelectedOne() {
    instance.addRegions(List.of(new ServerRegion("kz", "Kazakhstan")));
    String usual = "https://content.faforever.com/dfc-config.json";
    String russia = "https://content.ru.faforever.com/dfc-config.json";
    String kazakhstan = "https://content.kz.faforever.com/dfc-config.json";

    assertEquals(List.of(usual, russia, kazakhstan), new ArrayList<>(instance.inEveryRegion(usual)));

    instance.selectRegion("kz");
    assertEquals(List.of(kazakhstan, usual, russia), new ArrayList<>(instance.inEveryRegion(usual)));
  }

  @Test
  public void testARegionTheClientDoesNotShipWithIsTaken() {
    instance.updateFromEndpoint(endpoint("faforever.com"));

    // Saved by the player before, and the config that names it isn't read yet
    instance.selectRegion("kz");
    assertAddresses("kz.faforever.com", "kz.faforever.com");
    assertEquals("kz", instance.getRegion().name());

    instance.addRegions(List.of(new ServerRegion("kz", "Kazakhstan")));
    assertEquals("Kazakhstan", instance.getRegion().name());

    instance.selectRegion("");
    assertAddresses("faforever.com", "faforever.com");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "RUSSIA", "a.b", "evil.example/", " "})
  public void testAnIdThatIsNoPartOfAnAddressMeansTheUsualAddresses(String id) {
    instance.updateFromEndpoint(endpoint("faforever.com"));
    instance.selectRegion("ru");

    instance.selectRegion(id);

    assertEquals(ServerRegion.DIRECT, instance.getRegion());
    assertAddresses("faforever.com", "faforever.com");

    instance.addRegions(List.of(new ServerRegion(id, "Name")));
    assertEquals(1, instance.getRegions().size());
  }

  @Test
  public void testTheShippedSettingsReadTheClientConfigThroughTheRelayInRussiaToo() throws Exception {
    PropertySource<?> settings = new YamlPropertySourceLoader()
        .load("application", new ClassPathResource("application.yml")).getFirst();

    ClientProperties shipped = new Binder(ConfigurationPropertySources.from(settings))
        .bind("faf-client", ClientProperties.class).get();

    assertEquals(List.of(new ServerRegion("ru", "Russia")), shipped.getRegions());
    assertEquals(List.of("https://content.faforever.com/dfc-config.json", "https://content.ru.faforever.com/dfc-config.json"),
                 new ArrayList<>(shipped.inEveryRegion(shipped.getClientConfigUrl())));
  }

  @Test
  public void testRegionLeavesALocalServerAlone() {
    ServerEndpoints local = new ServerEndpoints();
    local.setName("Local server");
    local.setApi(new UrlEndpoint());
    local.getApi().setUrl("http://localhost:8010");
    instance.selectRegion("ru");

    instance.updateFromEndpoint(local);

    assertEquals("http://localhost:8010", instance.getApi().getBaseUrl());
  }

  private void assertAddresses(String serverDomain, String shippedDomain) {
    assertEquals("https://api." + serverDomain, instance.getApi().getBaseUrl());
    assertEquals("https://user." + serverDomain, instance.getUser().getBaseUrl());
    assertEquals("https://hydra." + serverDomain, instance.getOauth().getBaseUrl());
    assertEquals("chat." + serverDomain, instance.getIrc().getHost());
    assertEquals("https://content." + shippedDomain, instance.getVault().getBaseUrl());
    assertEquals("https://content." + shippedDomain + "/maps/%s.zip", instance.getVault().getMapDownloadUrlFormat());
    assertEquals("https://content." + shippedDomain + "/maps/previews/%s/%s.png",
                 instance.getVault().getMapPreviewUrlFormat());
    assertEquals("https://replay." + shippedDomain + "/%s", instance.getVault().getReplayDownloadUrlFormat());
    assertEquals("https://content." + shippedDomain + "/faf/ForgedAlliance.exe",
                 instance.getForgedAlliance().getExeUrl());
    assertEquals("https://www." + shippedDomain, instance.getWebsite().getBaseUrl());
    assertEquals("https://www." + shippedDomain + "/newshub", instance.getWebsite().getNewsHubUrl());
    assertEquals("https://www." + shippedDomain + "/rules", instance.getLinks().get("linksRules"));
    assertEquals("https://twitch.tv/faflive", instance.getLinks().get("twitch"));
    assertEquals(List.of("https://downloads." + shippedDomain + "/ice-adapter/%1$s.jar", "https://github.com/FAForever/%1$s.jar"),
                 instance.getIceAdapter().getDownloadUrlFormats());
    assertEquals(List.of("https://downloads." + shippedDomain + "/juice/%1$s.exe"),
                 instance.getJuiceIceAdapter().getWindowsDownloadUrlFormats());
    assertEquals(List.of("https://downloads." + shippedDomain + "/juice/%1$s"),
                 instance.getJuiceIceAdapter().getLinuxDownloadUrlFormats());
  }

  private static ServerEndpoints endpoint(String domain) {
    ServerEndpoints endpoints = new ServerEndpoints();
    endpoints.setName("Server");
    endpoints.setApi(new UrlEndpoint());
    endpoints.getApi().setUrl("https://api." + domain);
    endpoints.setUser(new UrlEndpoint());
    endpoints.getUser().setUrl("https://user." + domain);
    endpoints.setOauth(new OAuthEndpoint());
    endpoints.getOauth().setUrl("https://hydra." + domain);
    endpoints.setChat(new SocketEndpoint());
    endpoints.getChat().setHost("chat." + domain);
    endpoints.getChat().setPort(443);
    return endpoints;
  }
}
