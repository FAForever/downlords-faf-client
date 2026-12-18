package com.faforever.client.fa.relay.ice;

import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.fa.RebuiltEngineExecutable;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Picks the network for each game: the game's own links when the player chose {@link IceAdapterType#BUILT_IN} and the
 * exe can run them, an ICE adapter process otherwise. The other players need nothing: the game's links connect to an
 * ICE adapter as another adapter would.
 */
@Component
@Primary
@Lazy
@Slf4j
@RequiredArgsConstructor
public class IceAdapterSelector implements IceAdapter {

  private final IceAdapterImpl adapterProcess;
  private final NativeIceAdapter builtInNetwork;
  private final ForgedAllianceLaunchService forgedAllianceLaunchService;
  private final ForgedAlliancePrefs forgedAlliancePrefs;

  private volatile IceAdapter active;

  private IceAdapter active() {
    IceAdapter current = active;
    return current != null ? current : adapterProcess;
  }

  @Override
  public CompletableFuture<Integer> start(int gameId, boolean forceRelay) {
    IceAdapter chosen = adapterProcess;
    if (forgedAlliancePrefs.getIceAdapterType() == IceAdapterType.BUILT_IN) {
      if (RebuiltEngineExecutable.takesBuiltInNetwork(forgedAllianceLaunchService.getExecutablePath())) {
        chosen = builtInNetwork;
      } else {
        log.info("The game's exe can't run its own network, so game {} uses the Java ICE adapter", gameId);
      }
    }
    active = chosen;
    log.info("Network for game {}: {}", gameId, chosen == builtInNetwork ? "the game's own" : "ICE adapter");
    return chosen.start(gameId, forceRelay);
  }

  @Override
  public List<String> gameArguments() {
    return active().gameArguments();
  }

  @Override
  public void onIceAdapterStateChanged(String newState) {
    active().onIceAdapterStateChanged(newState);
  }

  @Override
  public void onGpgGameMessage(GpgGameOutboundMessage message) {
    active().onGpgGameMessage(message);
  }

  @Override
  public void stop() {
    active().stop();
  }

  @Override
  public void setIceServers(Collection<CoturnServer> coturnServers) {
    active().setIceServers(coturnServers);
  }
}
