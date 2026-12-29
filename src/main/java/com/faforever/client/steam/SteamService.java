package com.faforever.client.steam;

import com.codedisaster.steamworks.SteamAPI;
import com.codedisaster.steamworks.SteamException;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsMac;
import com.faforever.client.preferences.GeneralPrefs;
import com.faforever.client.preferences.Preferences;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
@Slf4j
public class SteamService implements InitializingBean, DisposableBean {

  private final GeneralPrefs generalPrefs;
  private final OperatingSystem operatingSystem;

  /** Present once the Steam API start was attempted; completes when the attempt has finished. */
  private CompletableFuture<Void> steamStart;

  public SteamService(Preferences preferences, OperatingSystem operatingSystem) {
    this.generalPrefs = preferences.getGeneral();
    this.operatingSystem = operatingSystem;
  }

  @Override
  public void afterPropertiesSet() {
    // Steam is not supported on macOS. This is a runtime check rather than a @Profile condition, because Spring AOT
    // fixes bean conditions at build time.
    if (operatingSystem instanceof OsMac || generalPrefs.getDisableSteamStart()) {
      return;
    }

    // Loading the native libraries and initializing the API is slow and nothing waits for it, so keep it off the
    // startup path.
    steamStart = CompletableFuture.runAsync(this::startSteamApi, runnable -> Thread.ofPlatform()
                                                                                   .name("steam-start")
                                                                                   .daemon()
                                                                                   .start(runnable));
  }

  private void startSteamApi() {
    try {
      log.info("Starting the Steam API");
      SteamAPI.loadLibraries();
      if (SteamAPI.init()) {
        log.debug("Steam API started");
      } else {
        log.debug("Steam API failed to start");
      }
    } catch (SteamException | RuntimeException | LinkageError e) {
      log.warn("Unable to start Steam API", e);
    }
  }

  @Override
  public void destroy() {
    if (steamStart == null) {
      return;
    }

    try {
      steamStart.get(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException | TimeoutException e) {
      log.warn("Steam API start did not finish before shutdown", e);
      return;
    }

    log.info("Stopping the Steam API");
    if (SteamAPI.isSteamRunning()) {
      SteamAPI.shutdown();
      log.debug("Steam API stopped");
    }
  }

}
