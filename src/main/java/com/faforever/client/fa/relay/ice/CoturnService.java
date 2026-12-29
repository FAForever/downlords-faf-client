package com.faforever.client.fa.relay.ice;

import com.faforever.client.api.FafApiAccessor;
import com.faforever.client.api.IceServer;
import com.faforever.client.api.IceServerResponse;
import com.faforever.client.api.IceSession;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.commons.api.dto.CoturnServer;
import lombok.RequiredArgsConstructor;
import org.jetbrains.annotations.Nullable;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.Set;


@Lazy
@RequiredArgsConstructor
@Service
public class CoturnService {

  private final FafApiAccessor fafApiAccessor;
  private final ForgedAlliancePrefs forgedAlliancePrefs;
  private final ClientProperties clientProperties;

  public Flux<IceServer> getActiveCoturns() {
    return fafApiAccessor.getApiObject("/ice/server", IceServerResponse.class)
                         .flatMapIterable(IceServerResponse::servers)
                         .switchIfEmpty(Flux.empty());
  }

  public Mono<IceSession> getIceSession(int gameId) {
    Set<String> preferredCoturns = forgedAlliancePrefs.getPreferredCoturnIds();
    return fafApiAccessor.getApiObject("/ice/session/game/" + gameId, IceSession.class).map(session -> {
      if (session.servers().stream().noneMatch(server -> preferredCoturns.contains(server.getId()))) {
        return session;
      }

      String regionRelayId = getRegionRelayId();
      List<CoturnServer> servers = session.servers()
                                          .stream()
                                          .filter(server -> preferredCoturns.contains(server.getId())
                                              || Objects.equals(regionRelayId, server.getId()))
                                          .toList();
      return new IceSession(session.id(), session.forceRelay(), servers);
    });
  }

  /**
   * The relay the API adds to the session in a region, {@code turn.region.example.com} for
   * {@code api.region.example.com}. It is kept beside the preferred ones: a player who selected a region may not reach
   * the others. Without a region there is none, and the player's preference decides alone.
   */
  @Nullable
  private String getRegionRelayId() {
    if (clientProperties.getRegion().equals(ServerRegion.DIRECT)) {
      return null;
    }
    String apiHost = String.valueOf(URI.create(clientProperties.getApi().getBaseUrl()).getHost());
    return "turn." + apiHost.replaceFirst("^api\\.", "");
  }

}
