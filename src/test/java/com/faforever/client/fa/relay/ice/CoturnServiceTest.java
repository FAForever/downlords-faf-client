package com.faforever.client.fa.relay.ice;

import com.faforever.client.api.FafApiAccessor;
import com.faforever.client.api.IceServerResponse;
import com.faforever.client.api.IceSession;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.mapstruct.IceServerMapper;
import com.faforever.client.mapstruct.MapperSetup;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.api.dto.CoturnServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class CoturnServiceTest extends ServiceTest {
  @InjectMocks
  private CoturnService instance;

  @Mock
  private FafApiAccessor fafApiAccessor;

  @Spy
  private IceServerMapper iceServerMapper = Mappers.getMapper(IceServerMapper.class);
  @Spy
  private ForgedAlliancePrefs forgedAlliancePrefs;
  @Spy
  private ClientProperties clientProperties = new ClientProperties();

  @BeforeEach
  public void setUp() throws Exception {
    MapperSetup.injectMappers(iceServerMapper);
    clientProperties.selectRegion("ru");
    clientProperties.getApi().setBaseUrl("https://api.region.example.com");
  }

  @Test
  public void testGetActiveCoturns() {
    when(fafApiAccessor.getApiObject("/ice/server", IceServerResponse.class)).thenReturn(Mono.empty());
    instance.getActiveCoturns();
    verify(fafApiAccessor).getApiObject("/ice/server", IceServerResponse.class);
  }

  @Test
  public void TestGetIceSessionNoActiveSelected() {
    forgedAlliancePrefs.getPreferredCoturnIds().add("1");

    CoturnServer otherServer = new CoturnServer();
    otherServer.setId("0");
    when(fafApiAccessor.getApiObject(any(), any())).thenReturn(
        Mono.just(new IceSession("someSessionId", false, List.of(otherServer))));

    StepVerifier.create(instance.getIceSession(123))
                .assertNext(session -> assertThat(session.servers(), contains(otherServer)))
                .verifyComplete();

    verify(fafApiAccessor).getApiObject(endsWith("123"), eq(IceSession.class));
  }

  @Test
  public void testGetIceSessionNonePreferredSelected() {
    CoturnServer otherServer = new CoturnServer();
    otherServer.setId("0");
    when(fafApiAccessor.getApiObject(any(), any())).thenReturn(
        Mono.just(new IceSession("someSessionId", false, List.of(otherServer))));

    StepVerifier.create(instance.getIceSession(123))
                .assertNext(session -> assertThat(session.servers(), contains(otherServer)))
                .verifyComplete();

    verify(fafApiAccessor).getApiObject(endsWith("123"), eq(IceSession.class));
  }

  @Test
  public void testGetIceSessionKeepsTheRegionsOwnRelayBesideThePreferredOnes() {
    forgedAlliancePrefs.getPreferredCoturnIds().add("1");

    CoturnServer regionRelay = coturnServer("turn.region.example.com");
    CoturnServer selectedServer = coturnServer("1");
    when(fafApiAccessor.getApiObject(any(), any())).thenReturn(Mono.just(
        new IceSession("someSessionId", false, List.of(regionRelay, coturnServer("0"), selectedServer))));

    StepVerifier.create(instance.getIceSession(123))
                .assertNext(session -> assertThat(session.servers(), contains(regionRelay, selectedServer)))
                .verifyComplete();

    verify(fafApiAccessor).getApiObject(endsWith("123"), eq(IceSession.class));
  }

  @Test
  public void testGetIceSessionOnlyHasThePreferredOnesWithoutARegion() {
    clientProperties.selectRegion("");
    forgedAlliancePrefs.getPreferredCoturnIds().add("1");

    CoturnServer selectedServer = coturnServer("1");
    when(fafApiAccessor.getApiObject(any(), any())).thenReturn(Mono.just(
        new IceSession("someSessionId", false, List.of(coturnServer("turn.region.example.com"), selectedServer))));

    StepVerifier.create(instance.getIceSession(123))
                .assertNext(session -> assertThat(session.servers(), contains(selectedServer)))
                .verifyComplete();

    verify(fafApiAccessor).getApiObject(endsWith("123"), eq(IceSession.class));
  }

  @Test
  public void testGetIceSessionOutdatedPreferenceKeepsAllBesideTheRegionsOwnRelay() {
    forgedAlliancePrefs.getPreferredCoturnIds().add("gone");

    CoturnServer regionRelay = coturnServer("turn.region.example.com");
    CoturnServer otherServer = coturnServer("0");
    when(fafApiAccessor.getApiObject(any(), any())).thenReturn(
        Mono.just(new IceSession("someSessionId", false, List.of(regionRelay, otherServer))));

    StepVerifier.create(instance.getIceSession(123))
                .assertNext(session -> assertThat(session.servers(), contains(regionRelay, otherServer)))
                .verifyComplete();

    verify(fafApiAccessor).getApiObject(endsWith("123"), eq(IceSession.class));
  }

  private static CoturnServer coturnServer(String id) {
    CoturnServer server = new CoturnServer();
    server.setId(id);
    return server;
  }

  @Test
  public void testGetIceSessionActiveSelected() {
    forgedAlliancePrefs.getPreferredCoturnIds().add("1");

    CoturnServer otherServer = new CoturnServer();
    otherServer.setId("0");
    CoturnServer selectedServer = new CoturnServer();
    selectedServer.setId("1");
    when(fafApiAccessor.getApiObject(any(), any())).thenReturn(
        Mono.just(new IceSession("someSessionId", false, List.of(otherServer, selectedServer))));

    StepVerifier.create(instance.getIceSession(123))
                .assertNext(session -> assertThat(session.servers(), contains(selectedServer)))
                .verifyComplete();

    verify(fafApiAccessor).getApiObject(endsWith("123"), eq(IceSession.class));
  }
}
