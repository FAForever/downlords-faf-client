package com.faforever.client.fa.relay.ice;

import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GameType;
import com.faforever.commons.lobby.GpgGameOutboundMessage;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Starts or stops the ICE adapter process.
 */
public interface IceAdapter {

  void onIceAdapterStateChanged(String newState);

  void onGpgGameMessage(GpgGameOutboundMessage message);

  CompletableFuture<Integer> start(int gameId, boolean forceRelay);

  void stop();

  void setIceServers(Collection<CoturnServer> coturnServers);

  /** The type of the game about to start, before {@link #start}. */
  void setGameType(GameType gameType);

  void joinGame(String remotePlayerLogin, int remotePlayerId);

  void hostGame(String mapName);

  void connectToPeer(String remotePlayerLogin, int remotePlayerId, boolean offer);

  void disconnectFromPeer(int remotePlayerId);

  void iceMsg(int remotePlayerId, Object message);

  /** What the game's command line needs for this network, after {@link #start}. */
  default List<String> gameArguments() {
    return List.of();
  }
}
