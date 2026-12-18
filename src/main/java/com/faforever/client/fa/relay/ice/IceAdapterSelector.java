package com.faforever.client.fa.relay.ice;

import com.faforever.client.fa.ForgedAllianceLaunchService;
import com.faforever.client.fa.RebuiltEngineExecutable;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.ConnectToPeerGpgCommand;
import com.faforever.commons.lobby.DisconnectFromPeerGpgCommand;
import com.faforever.commons.lobby.GameLaunchResponse;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.GpgGameOutboundMessage;
import com.faforever.commons.lobby.HostGameGpgCommand;
import com.faforever.commons.lobby.IceMsgGpgCommand;
import com.faforever.commons.lobby.JoinGameGpgCommand;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Picks the network for each game and passes the lobby server's game messages to it: the game's own links when the
 * player chose {@link IceAdapterType#BUILT_IN} and the exe can run them, an ICE adapter process otherwise. The other
 * players need nothing: the game's links connect to an ICE adapter as another adapter would.
 */
@Component
@Primary
@Lazy
@Slf4j
@RequiredArgsConstructor
public class IceAdapterSelector implements IceAdapter, InitializingBean {

  private final IceAdapterImpl adapterProcess;
  private final NativeIceAdapter builtInNetwork;
  private final ForgedAllianceLaunchService forgedAllianceLaunchService;
  private final ForgedAlliancePrefs forgedAlliancePrefs;
  private final FafServerAccessor fafServerAccessor;

  private volatile IceAdapter selectedAdapter;
  private volatile GameType gameType;

  @Override
  public void afterPropertiesSet() {
    fafServerAccessor.getEvents(GameLaunchResponse.class)
                     .doOnNext(message -> gameType = message.getGameType())
                     .doOnError(throwable -> log.warn("Unable to update game type", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(JoinGameGpgCommand.class)
                     .doOnNext(message -> toSelected(adapter -> adapter.joinGame(message.getUsername(), message.getPeerUid())))
                     .doOnError(throwable -> log.warn("Unable to join game", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(HostGameGpgCommand.class)
                     .doOnNext(message -> toSelected(adapter -> adapter.hostGame(message.getMap())))
                     .doOnError(throwable -> log.warn("Unable to host game", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(ConnectToPeerGpgCommand.class)
                     .doOnNext(message -> toSelected(adapter -> adapter.connectToPeer(message.getUsername(),
                                                                                       message.getPeerUid(),
                                                                                       message.isOffer())))
                     .doOnError(throwable -> log.warn("Unable to connect to peer", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(DisconnectFromPeerGpgCommand.class)
                     .doOnNext(message -> toSelected(adapter -> adapter.disconnectFromPeer(message.getUid())))
                     .doOnError(throwable -> log.warn("Unable to disconnect from peer", throwable))
                     .retry()
                     .subscribe();
    fafServerAccessor.getEvents(IceMsgGpgCommand.class)
                     .doOnNext(message -> toSelected(adapter -> adapter.iceMsg(message.getSender(), message.getRecord())))
                     .doOnError(throwable -> log.warn("Unable to ice msg", throwable))
                     .retry()
                     .subscribe();
  }

  /** A lobby server message for the running game's network; with no game running there is nothing to pass it to. */
  private void toSelected(Consumer<IceAdapter> call) {
    IceAdapter adapter = selectedAdapter;
    if (adapter == null) {
      log.debug("No game is running, so its network doesn't get the lobby server's message");
      return;
    }
    call.accept(adapter);
  }

  private IceAdapter selected() {
    IceAdapter adapter = selectedAdapter;
    if (adapter == null) {
      throw new IllegalStateException("No network was selected: start must be called first");
    }
    return adapter;
  }

  @Override
  public CompletableFuture<Integer> start(int gameId, boolean forceRelay) {
    IceAdapter previous = selectedAdapter;
    if (previous != null) {
      log.warn("Game {} starts while the network of another game is still selected; stopping that one", gameId);
      stop();
    }
    IceAdapter chosen = adapterProcess;
    if (forgedAlliancePrefs.getIceAdapterType() == IceAdapterType.BUILT_IN) {
      if (RebuiltEngineExecutable.takesBuiltInNetwork(forgedAllianceLaunchService.getExecutablePath())) {
        chosen = builtInNetwork;
      } else {
        log.info("The game's exe can't run its own network, so game {} uses the Java ICE adapter", gameId);
      }
    }
    log.info("Network for game {}: {}", gameId, chosen == builtInNetwork ? "the game's own" : "ICE adapter");
    chosen.setGameType(gameType);
    selectedAdapter = chosen;
    return chosen.start(gameId, forceRelay);
  }

  @Override
  public void stop() {
    IceAdapter adapter = selectedAdapter;
    selectedAdapter = null;
    if (adapter != null) {
      adapter.stop();
    }
  }

  @Override
  public List<String> gameArguments() {
    return selected().gameArguments();
  }

  @Override
  public void onIceAdapterStateChanged(String newState) {
    selected().onIceAdapterStateChanged(newState);
  }

  @Override
  public void onGpgGameMessage(GpgGameOutboundMessage message) {
    selected().onGpgGameMessage(message);
  }

  @Override
  public void setIceServers(Collection<CoturnServer> coturnServers) {
    selected().setIceServers(coturnServers);
  }

  @Override
  public void setGameType(GameType gameType) {
    this.gameType = gameType;
  }

  @Override
  public void joinGame(String remotePlayerLogin, int remotePlayerId) {
    selected().joinGame(remotePlayerLogin, remotePlayerId);
  }

  @Override
  public void hostGame(String mapName) {
    selected().hostGame(mapName);
  }

  @Override
  public void connectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer) {
    selected().connectToPeer(remotePlayerLogin, remotePlayerId, offer);
  }

  @Override
  public void disconnectFromPeer(int remotePlayerId) {
    selected().disconnectFromPeer(remotePlayerId);
  }

  @Override
  public void iceMsg(int remotePlayerId, Object message) {
    selected().iceMsg(remotePlayerId, message);
  }
}
