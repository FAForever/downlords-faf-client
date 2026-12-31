package com.faforever.client.fa.relay.ice;

import com.faforever.commons.api.dto.CoturnServer;
import com.faforever.commons.lobby.GpgGameOutboundMessage;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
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

  /** What the game's command line needs for the network chosen by {@link #start}. */
  default List<String> gameArguments() {
    return List.of();
  }

  /** Whether a crashed game can be started again to go on in its match. */
  default boolean canReturn() {
    return false;
  }

  /** How long the match still waits for the player, over every crash; empty if it has no such limit. */
  default Optional<Duration> returnTimeLeft() {
    return Optional.empty();
  }

  /** Why the last try to go on in the match failed, if another one may work; empty if the game failed otherwise. */
  default Optional<String> returnRetryReason() {
    return Optional.empty();
  }

  /**
   * Gets ready for the crashed game to connect again and gives what its command line needs, in place of
   * {@link #gameArguments}, to go on in its match.
   */
  default List<String> returnArguments() {
    throw new UnsupportedOperationException("This network can't take a game back into its match");
  }
}
