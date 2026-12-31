package com.faforever.client.user;

import com.faforever.client.api.DeviceCodeResponse;
import com.faforever.client.api.FafApiAccessor;
import com.faforever.client.api.TokenRetriever;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.net.ConnectionState;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.preferences.LoginPrefs;
import com.faforever.client.remote.FafServerAccessor;
import com.faforever.commons.api.dto.MeResult;
import com.faforever.commons.lobby.Player;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.function.TupleUtils;
import reactor.util.function.Tuple2;

import java.util.concurrent.atomic.AtomicBoolean;

@Lazy
@Service
@RequiredArgsConstructor
@Slf4j
public class LoginService implements InitializingBean {

  private final ReadOnlyBooleanWrapper loggedIn = new ReadOnlyBooleanWrapper(false);
  private final ReadOnlyObjectWrapper<MeResult> ownUser = new ReadOnlyObjectWrapper<>();
  private final ReadOnlyObjectWrapper<Player> ownPlayer = new ReadOnlyObjectWrapper<>();
  private final Disposable.Swap lobbyReconnect = Disposables.swap();

  private final ClientProperties clientProperties;
  private final FafServerAccessor fafServerAccessor;
  private final FafApiAccessor fafApiAccessor;
  private final TokenRetriever tokenRetriever;
  private final NotificationService notificationService;
  private final LoginPrefs loginPrefs;

  @Override
  public void afterPropertiesSet() throws Exception {
    tokenRetriever.invalidationFlux().doOnNext(_ -> {
      if (loggedIn.get()) {
        notificationService.addImmediateInfoNotification("session.expired.message");
        logOut();
      }
    }).doOnError(throwable -> log.error("Error invalidation", throwable)).retry().subscribe();
  }

  public Mono<DeviceCodeResponse> startDeviceLogin() {
    log.info("Starting device authorization flow");
    return tokenRetriever.initializeDeviceFlow();
  }

  public Mono<Void> login(DeviceCodeResponse deviceCode) {
    log.info("Logging in with device code");
    return login(tokenRetriever.loginWithDeviceCode(deviceCode));
  }

  public Mono<Void> loginWithRefreshToken() {
    log.info("Logging in with refresh token");
    return login(tokenRetriever.loginWithRefreshToken());
  }

  /** Whatever a cancelled login already has, a token or a connection, must not end up in the next one. */
  private Mono<Void> login(Mono<Void> tokenLogin) {
    Mono<Tuple2<MeResult, Player>> serviceLogin = Mono.zip(loginToApi(), Mono.defer(this::loginToLobbyServer));
    return Mono.defer(() -> {
      // The answers and the cancellation come on different threads; the first one decides
      AtomicBoolean decided = new AtomicBoolean();
      return tokenLogin.then(serviceLogin.doOnNext(TupleUtils.consumer((meResult, mePlayer) -> {
        if (Integer.parseInt(meResult.getUserId()) != mePlayer.getId()) {
          throw new IllegalStateException("Different player logged into server and api");
        }

        if (decided.compareAndSet(false, true)) {
          ownUser.set(meResult);
          ownPlayer.set(mePlayer);
          loggedIn.set(true);
        }
      })).doOnError(throwable -> resetLoginState())).then().doFinally(signalType -> {
        if (signalType == SignalType.CANCEL && decided.compareAndSet(false, true)) {
          endSession();
          tokenRetriever.invalidateAccessToken();
        }
      });
    });
  }

  private Mono<MeResult> loginToApi() {
    return Mono.fromRunnable(fafApiAccessor::authorize).then(Mono.defer(fafApiAccessor::getMe));
  }

  private Mono<Player> loginToLobbyServer() {
    ConnectionState lobbyConnectionState = fafServerAccessor.getConnectionState();
    Player player = ownPlayer.get();
    if (lobbyConnectionState == ConnectionState.CONNECTED && player != null) {
      return Mono.just(player);
    }
    return fafServerAccessor.connectAndLogIn();
  }

  public String getUsername() {
    return getOwnUser().getUserName();
  }

  public Integer getUserId() {
    return Integer.parseInt(getOwnUser().getUserId());
  }

  public void logOut() {
    log.info("Logging out");
    resetLoginState();
  }

  private void resetLoginState() {
    loginPrefs.setRememberMe(false);
    endSession();
    tokenRetriever.invalidateToken();
  }

  private void endSession() {
    synchronized (lobbyReconnect) {
      lobbyReconnect.update(null);
    }
    fafApiAccessor.reset();
    fafServerAccessor.disconnect();
    ownUser.set(null);
    ownPlayer.set(null);
    loggedIn.set(false);
  }

  public MeResult getOwnUser() {
    return ownUser.get();
  }

  public Player getOwnPlayer() {
    return ownPlayer.get();
  }

  public ReadOnlyObjectProperty<Player> ownPlayerProperty() {
    return ownPlayer.getReadOnlyProperty();
  }

  public ConnectionState getConnectionState() {
    return fafServerAccessor.getConnectionState();
  }

  public ReadOnlyObjectProperty<ConnectionState> connectionStateProperty() {
    return fafServerAccessor.connectionStateProperty();
  }

  public void reconnectToLobby() {
    synchronized (lobbyReconnect) {
      lobbyReconnect.update(fafServerAccessor.reconnect().subscribe(myPlayer -> {
        if (myPlayer.getId() != Integer.parseInt(getOwnUser().getUserId())) {
          throw new IllegalStateException("Logged in as unexpected user");
        }
      }, throwable -> {
        log.error("Could not reconnect to server", throwable);
        notificationService.addImmediateErrorNotification(throwable, "login.failed");
        logOut();
      }));
    }
  }

  public boolean isLoggedIn() {
    return loggedIn.get();
  }

  public ReadOnlyBooleanProperty loggedInProperty() {
    return loggedIn.getReadOnlyProperty();
  }
}
