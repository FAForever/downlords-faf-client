package com.faforever.client.config;

import com.faforever.client.update.ClientConfiguration.ServerEndpoints;
import com.faforever.client.update.ClientConfiguration.UrlEndpoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ClientPropertiesTest {

  private ClientProperties instance;

  @BeforeEach
  public void setUp() {
    instance = new ClientProperties();
    instance.getVault().setBaseUrl("https://content.example.com");
    instance.getVault().setMapDownloadUrlFormat("https://content.example.com/maps/%s.zip");
    instance.getVault().setMapPreviewUrlFormat("https://content.example.com/maps/previews/%s/%s.png");
    instance.getVault().setReplayDownloadUrlFormat("https://replay.example.com/%s");
    instance.getVault().setMapRulesUrl("https://wiki.example.com/rules");
    instance.getForgedAlliance().setExeUrl("https://content.example.com/faf/ForgedAlliance.exe");
    instance.getWebsite().setBaseUrl("https://www.example.com");
    instance.getWebsite().setReportUrl("https://www.example.com/account/report");
    instance.getWebsite().setNewsHubUrl("https://www.example.com/newshub");
    instance.getLinks().put("linksRules", "https://www.example.com/rules");
    instance.getLinks().put("wiki", "https://wiki.example.com/");
  }

  @Test
  public void testContentEndpointMovesEveryAddressBuiltOnIt() {
    ServerEndpoints endpoints = endpoints();
    endpoints.setContent(urlEndpoint("https://content.region.example.com/"));

    instance.updateFromEndpoint(endpoints);

    assertEquals("https://content.region.example.com", instance.getVault().getBaseUrl());
    assertEquals("https://content.region.example.com/maps/%s.zip", instance.getVault().getMapDownloadUrlFormat());
    assertEquals("https://content.region.example.com/maps/previews/%s/%s.png",
                 instance.getVault().getMapPreviewUrlFormat());
    assertEquals("https://content.region.example.com/faf/ForgedAlliance.exe", instance.getForgedAlliance().getExeUrl());
    assertEquals("https://wiki.example.com/rules", instance.getVault().getMapRulesUrl());
  }

  @Test
  public void testReplayEndpointSetsTheDownloadFormat() {
    ServerEndpoints endpoints = endpoints();
    endpoints.setReplay(urlEndpoint("https://replay.region.example.com"));

    instance.updateFromEndpoint(endpoints);

    assertEquals("https://replay.region.example.com/%s", instance.getVault().getReplayDownloadUrlFormat());
  }

  @Test
  public void testWebsiteEndpointMovesItsLinksAndLeavesTheOthers() {
    ServerEndpoints endpoints = endpoints();
    endpoints.setWebsite(urlEndpoint("https://www.region.example.com"));

    instance.updateFromEndpoint(endpoints);

    assertEquals("https://www.region.example.com", instance.getWebsite().getBaseUrl());
    assertEquals("https://www.region.example.com/account/report", instance.getWebsite().getReportUrl());
    assertEquals("https://www.region.example.com/newshub", instance.getWebsite().getNewsHubUrl());
    assertEquals("https://www.region.example.com/rules", instance.getLinks().get("linksRules"));
    assertEquals("https://wiki.example.com/", instance.getLinks().get("wiki"));
  }

  @Test
  public void testAnAddressTheLobbyNamedIsFetchedFromTheSelectedContentAddress() {
    String avatar = "https://content.example.com/faf/avatars/a.png";
    String elsewhere = "https://images.example.org/a.png";
    assertEquals(avatar, instance.onSelectedContent(avatar));

    ServerEndpoints region = endpoints();
    region.setContent(urlEndpoint("https://content.region.example.com"));
    instance.updateFromEndpoint(region);

    assertEquals("https://content.region.example.com/faf/avatars/a.png", instance.onSelectedContent(avatar));
    assertEquals(elsewhere, instance.onSelectedContent(elsewhere));

    ServerEndpoints main = endpoints();
    main.setContent(urlEndpoint("https://content.example.com"));
    instance.updateFromEndpoint(main);

    assertEquals(avatar, instance.onSelectedContent(avatar));
  }

  @Test
  public void testSwitchingBetweenEndpointsKeepsFollowingTheSelection() {
    ServerEndpoints region = endpoints();
    region.setContent(urlEndpoint("https://content.region.example.com"));
    ServerEndpoints main = endpoints();
    main.setContent(urlEndpoint("https://content.example.com"));

    instance.updateFromEndpoint(region);
    instance.updateFromEndpoint(main);

    assertEquals("https://content.example.com/maps/%s.zip", instance.getVault().getMapDownloadUrlFormat());
  }

  @Test
  public void testEndpointWithoutTheNewAddressesBringsTheShippedOnesBack() {
    ServerEndpoints region = endpoints();
    region.setContent(urlEndpoint("https://content.region.example.com"));
    region.setReplay(urlEndpoint("https://replay.region.example.com"));
    region.setWebsite(urlEndpoint("https://www.region.example.com"));

    instance.updateFromEndpoint(region);
    instance.updateFromEndpoint(endpoints());

    assertEquals("https://content.example.com", instance.getVault().getBaseUrl());
    assertEquals("https://content.example.com/maps/%s.zip", instance.getVault().getMapDownloadUrlFormat());
    assertEquals("https://content.example.com/maps/previews/%s/%s.png", instance.getVault().getMapPreviewUrlFormat());
    assertEquals("https://content.example.com/faf/ForgedAlliance.exe", instance.getForgedAlliance().getExeUrl());
    assertEquals("https://replay.example.com/%s", instance.getVault().getReplayDownloadUrlFormat());
    assertEquals("https://www.example.com", instance.getWebsite().getBaseUrl());
    assertEquals("https://www.example.com/account/report", instance.getWebsite().getReportUrl());
    assertEquals("https://www.example.com/newshub", instance.getWebsite().getNewsHubUrl());
    assertEquals("https://www.example.com/rules", instance.getLinks().get("linksRules"));
    assertEquals("https://content.example.com/a.png", instance.onSelectedContent("https://content.example.com/a.png"));
  }

  @Test
  public void testEndpointWithoutTheNewAddressesChangesNothing() {
    instance.updateFromEndpoint(endpoints());

    assertEquals("https://content.example.com", instance.getVault().getBaseUrl());
    assertEquals("https://content.example.com/maps/%s.zip", instance.getVault().getMapDownloadUrlFormat());
    assertEquals("https://replay.example.com/%s", instance.getVault().getReplayDownloadUrlFormat());
    assertEquals("https://www.example.com", instance.getWebsite().getBaseUrl());
    assertEquals("https://www.example.com/rules", instance.getLinks().get("linksRules"));
  }

  private static ServerEndpoints endpoints() {
    ServerEndpoints endpoints = new ServerEndpoints();
    endpoints.setName("Region");
    return endpoints;
  }

  private static UrlEndpoint urlEndpoint(String url) {
    UrlEndpoint endpoint = new UrlEndpoint();
    endpoint.setUrl(url);
    return endpoint;
  }
}
