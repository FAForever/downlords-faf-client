package com.faforever.client.config;

import com.faforever.client.update.ClientConfiguration.OAuthEndpoint;
import com.faforever.client.update.ClientConfiguration.ServerEndpoints;
import com.faforever.client.update.ClientConfiguration.SocketEndpoint;
import com.faforever.client.update.ClientConfiguration.UrlEndpoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URL;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ClientPropertiesTest {

  private ClientProperties instance;

  @BeforeEach
  public void setUp() {
    instance = new ClientProperties();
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

    instance.setRegion(ServerRegion.RUSSIA);
    assertAddresses("ru.faforever.com", "ru.faforever.com");

    instance.setRegion(ServerRegion.DEFAULT);
    assertAddresses("faforever.com", "faforever.com");
  }

  @Test
  public void testServerSelectedLaterIsReachedTheSameWay() {
    instance.setRegion(ServerRegion.RUSSIA);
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
    URL withSpace = new URL("https://content.faforever.com/faf/avatars/a b.png");
    URL other = new URL("https://example.org/a map.zip");
    instance.setRegion(ServerRegion.RUSSIA);

    assertEquals("https://content.ru.faforever.com/maps/a.v0001.zip", instance.inRegion(map).toExternalForm());
    assertEquals(file, instance.inRegion(file));
    assertEquals("https://content.ru.faforever.com/faf/avatars/a b.png", instance.inRegion(withSpace).toExternalForm());
    assertEquals(other, instance.inRegion(other));
  }

  @Test
  public void testRegionLeavesALocalServerAlone() {
    ServerEndpoints local = new ServerEndpoints();
    local.setName("Local server");
    local.setApi(new UrlEndpoint());
    local.getApi().setUrl("http://localhost:8010");
    instance.setRegion(ServerRegion.RUSSIA);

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
