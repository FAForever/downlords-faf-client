package com.faforever.client.login;

import com.faforever.client.api.DeviceCodeResponse;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ClientProperties.Irc;
import com.faforever.client.config.ClientProperties.User;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.fx.FxApplicationThreadExecutor;
import com.faforever.client.fx.JavaFxUtil;
import com.faforever.client.fx.NodeController;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.game.GameRunner;
import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.DismissAction;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.notification.ServerNotification;
import com.faforever.client.notification.Severity;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.preferences.LoginPrefs;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.update.ClientConfiguration;
import com.faforever.client.update.ClientConfiguration.ServerEndpoints;
import com.faforever.client.update.ClientUpdateService;
import com.faforever.client.update.DownloadUpdateTask;
import com.faforever.client.update.UpdateInfo;
import com.faforever.client.update.Version;
import com.faforever.client.user.LoginService;
import com.faforever.client.util.ClipboardUtil;
import com.faforever.commons.lobby.LoginException;
import com.google.common.annotations.VisibleForTesting;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.util.StringConverter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@Slf4j
@RequiredArgsConstructor
public class LoginController extends NodeController<Pane> {
  private final OperatingSystem operatingSystem;
  private final GameRunner gameRunner;
  private final LoginService loginService;
  private final PreferencesService preferencesService;
  private final NotificationService notificationService;
  private final ClientProperties clientProperties;
  private final I18n i18n;
  private final ClientUpdateService clientUpdateService;
  private final PlatformService platformService;
  private final LoginPrefs loginPrefs;
  private final FxApplicationThreadExecutor fxApplicationThreadExecutor;

  public Pane messagesContainer;
  public Pane errorPane;
  public Pane loginFormPane;
  public Button loginButton;
  public Pane loginProgressPane;
  public Pane deviceCodePane;
  public Label userCodeLabel;
  public Region copyButtonSpacer;
  public Button copyCodeButton;
  public Hyperlink verificationUriHyperlink;
  public ComboBox<ServerEndpoints> environmentComboBox;
  public ComboBox<ServerRegion> regionComboBox;
  public Button downloadUpdateButton;
  public Button playOfflineButton;
  public Label loginErrorLabel;
  public Pane loginRoot;
  public GridPane serverConfigPane;
  public TextField userUrlField;
  public TextField replayServerHostField;
  public TextField replayServerPortField;
  public TextField ircServerHostField;
  public TextField ircServerPortField;
  public TextField apiBaseUrlField;
  public TextField oauthBaseUrlField;
  public CheckBox rememberMeCheckBox;
  @VisibleForTesting
  CompletableFuture<UpdateInfo> updateInfoFuture;
  private CompletableFuture<Void> initializeFuture;
  /** The login under way. Disposing of it cancels it. */
  private Disposable login = Disposables.disposed();
  private boolean loginCancelled;
  private String verificationUriComplete;

  @Override
  protected void onInitialize() {
    JavaFxUtil.bindManagedToVisible(downloadUpdateButton, loginErrorLabel, loginFormPane,
        serverConfigPane, errorPane, loginProgressPane, deviceCodePane, messagesContainer, loginButton);
    initializeRegion();
    updateInfoFuture = clientUpdateService.getNewestUpdate();

    messagesContainer.setVisible(false);
    downloadUpdateButton.setVisible(false);
    errorPane.setVisible(false);
    loginErrorLabel.setVisible(false);
    serverConfigPane.setVisible(false);
    deviceCodePane.setVisible(false);
    // Mirror the copy button's width on the left so the code stays centered under its caption.
    copyButtonSpacer.prefWidthProperty().bind(copyCodeButton.widthProperty());
    rememberMeCheckBox.setSelected(loginPrefs.isRememberMe());
    loginPrefs.rememberMeProperty().bindBidirectional(rememberMeCheckBox.selectedProperty());

    // fallback values if configuration is not read from remote
    populateEndpointFields();

    environmentComboBox.setConverter(new StringConverter<>() {
      @Override
      public String toString(ServerEndpoints serverEndpoints) {
        return serverEndpoints == null ? null : serverEndpoints.getName();
      }

      @Override
      public ServerEndpoints fromString(String string) {
        throw new UnsupportedOperationException("Not supported");
      }
    });

    ReadOnlyObjectProperty<ServerEndpoints> selectedEndpointProperty = environmentComboBox.getSelectionModel()
        .selectedItemProperty();

    selectedEndpointProperty.addListener(observable -> {
      ServerEndpoints serverEndpoints = environmentComboBox.getSelectionModel().getSelectedItem();

      if (serverEndpoints == null) {
        return;
      }

      clientProperties.updateFromEndpoint(serverEndpoints);

      populateEndpointFields();
    });

    JavaFxUtil.addListener(
        oauthBaseUrlField.textProperty(),
        observable -> clientProperties.getOauth().setBaseUrl(oauthBaseUrlField.getText())
    );

    if (clientProperties.isUseRemotePreferences()) {
      // On the application thread like the selection of the region: a sign-in finds its addresses all changed or none
      initializeFuture = preferencesService.getRemotePreferencesAsync()
                                           .thenAcceptAsync(this::applyClientConfiguration, fxApplicationThreadExecutor)
                                           .exceptionally(throwable -> {
                                             log.error("Could not read remote preferences", throwable);
                                             return null;
                                           });
    } else {
      initializeFuture = CompletableFuture.completedFuture(null);
    }
  }

  private void applyClientConfiguration(ClientConfiguration clientConfiguration) {
    List<ServerEndpoints> endpoints = clientConfiguration.getEndpoints();
    ServerEndpoints startingEndpoint = endpoints.stream()
                                                .filter(endpoint -> endpoint.getName().equals(loginPrefs.getEndpoint()))
                                                .findFirst()
                                                .orElse(endpoints.getFirst());

    clientProperties.addRegions(clientConfiguration.getRegions());
    clientProperties.updateFromEndpoint(startingEndpoint);

    String minimumVersion = clientConfiguration.getLatestRelease().getMinimumVersion();
    if (minimumVersion != null && Version.shouldUpdate(Version.getCurrentVersion(), minimumVersion)) {
      login.dispose();
      showClientOutdatedPane(minimumVersion);
      return;
    }

    showRegions();
    environmentComboBox.getItems().addAll(endpoints);
    environmentComboBox.getSelectionModel().select(startingEndpoint);
    loginPrefs.endpointProperty()
              .bind(environmentComboBox.getSelectionModel()
                                       .selectedItemProperty()
                                       .map(ServerEndpoints::getName)
                                       .when(showing));

    // Not when the player cancelled while the config was read, who is choosing something else now
    if (!loginCancelled && loginPrefs.isRememberMe() && loginPrefs.getRefreshToken() != null) {
      logIn(loginService.loginWithRefreshToken());
    }
  }

  private void initializeRegion() {
    regionComboBox.setConverter(new StringConverter<>() {
      @Override
      public String toString(ServerRegion serverRegion) {
        if (serverRegion == null) {
          return null;
        }
        return serverRegion.equals(ServerRegion.DIRECT) ?
            i18n.get("login.region.direct") :
            i18n.getOrDefault(serverRegion.name(), "login.region." + serverRegion.id());
      }

      @Override
      public ServerRegion fromString(String string) {
        throw new UnsupportedOperationException("Not supported");
      }
    });
    showRegions();
    regionComboBox.getSelectionModel().selectedItemProperty().subscribe((_, newRegion) -> {
      if (newRegion == null) {
        return;
      }
      loginPrefs.setRegion(newRegion.id());
      clientProperties.selectRegion(newRegion.id());
      populateEndpointFields();
    });
  }

  private void showRegions() {
    ServerRegion selectedRegion = clientProperties.getRegion();
    List<ServerRegion> regions = new ArrayList<>(clientProperties.getRegions());
    regions.addFirst(ServerRegion.DIRECT);
    regionComboBox.getItems().setAll(regions);
    regionComboBox.getSelectionModel().select(selectedRegion);
  }

  private void showClientOutdatedPane(String minimumVersion) {
    log.info("Client Update required");
    fxApplicationThreadExecutor.execute(() -> {
      errorPane.setVisible(true);
      loginErrorLabel.setText(i18n.get("login.clientTooOldError", Version.getCurrentVersion(), minimumVersion));
      loginErrorLabel.setVisible(true);

      if (operatingSystem.supportsUpdateInstall()) {
        downloadUpdateButton.setVisible(true);
      }

      loginProgressPane.setVisible(false);
      loginFormPane.setDisable(true);
      loginFormPane.setVisible(false);
      loginButton.setVisible(false);
      playOfflineButton.setVisible(false);
    });
  }

  private void populateEndpointFields() {
    fxApplicationThreadExecutor.execute(() -> {
      User user = clientProperties.getUser();
      userUrlField.setText(user.getBaseUrl());
      Irc irc = clientProperties.getIrc();
      ircServerHostField.setText(irc.getHost());
      ircServerPortField.setText(String.valueOf(irc.getPort()));
      apiBaseUrlField.setText(clientProperties.getApi().getBaseUrl());
      oauthBaseUrlField.setText(clientProperties.getOauth().getBaseUrl());
    });
  }

  public void onDownloadUpdateButtonClicked() {
    downloadUpdateButton.setDisable(true);
    log.info("Downloading update");
    updateInfoFuture
        .thenCompose(updateInfo -> {
          DownloadUpdateTask downloadUpdateTask = clientUpdateService.downloadAndInstallInBackground(updateInfo);

          downloadUpdateButton.textProperty()
              .bind(downloadUpdateTask.progressProperty().map(progress -> progress.doubleValue() < 0 ?
                  i18n.get("login.button.downloadPreparing") :
                  i18n.get("login.button.downloadProgress", progress)));
          return downloadUpdateTask.getFuture();
        })
        .exceptionallyAsync(throwable -> {
          // Without the update there is no way past this screen, so the player can try again
          log.warn("Could not download the required update", throwable);
          downloadUpdateButton.textProperty().unbind();
          downloadUpdateButton.setText(i18n.get("login.button.downloadUpdate"));
          downloadUpdateButton.setDisable(false);
          return null;
        }, fxApplicationThreadExecutor);
  }

  public void onLoginButtonClicked() {
    if (!login.isDisposed()) {
      return;
    }

    // The config may take as long as its limits allow; the window has to stay usable meanwhile.
    logIn(Mono.fromFuture(initializeFuture, true)
              .publishOn(fxApplicationThreadExecutor.asScheduler())
              .then(Mono.defer(this::logInWithDevice)));
  }

  private Mono<Void> logInWithDevice() {
    clientProperties.getUser()
        .setBaseUrl(userUrlField.getText());

    clientProperties.getIrc()
        .setHost(ircServerHostField.getText())
        .setPort(Integer.parseInt(ircServerPortField.getText()));

    clientProperties.getApi().setBaseUrl(apiBaseUrlField.getText());
    clientProperties.getOauth().setBaseUrl(oauthBaseUrlField.getText());

    return loginService.startDeviceLogin()
                       .publishOn(fxApplicationThreadExecutor.asScheduler())
                       .doOnNext(this::showDeviceCode)
                       .publishOn(Schedulers.boundedElastic())
                       .flatMap(deviceCode -> {
                         try {
                           platformService.showDocument(deviceCode.verificationUriComplete());
                         } catch (RuntimeException e) {
                           log.warn("Could not open the device authorization page; displaying the fallback UI", e);
                         }
                         return loginService.login(deviceCode);
                       });
  }

  /** Starts a login in place of the one under way, which may still be waiting for the client config. */
  private void logIn(Mono<Void> newLogin) {
    login.dispose();
    showLoginProgress();
    login = newLogin.subscribe(null, this::onLoginFailed);
  }

  public void onCancelLoginButtonClicked() {
    loginCancelled = true;
    login.dispose();
    showLoginForm();
  }

  public void onCopyUserCodeButtonClicked() {
    ClipboardUtil.copyToClipboard(userCodeLabel.getText());
  }

  public void onVerificationUriClicked() {
    // Open the complete URI (with the embedded user code and challenge); the bare verification URI is only shown as
    // readable link text but is rejected by the server without the flow parameters.
    platformService.showDocument(verificationUriComplete);
  }

  private void showDeviceCode(DeviceCodeResponse deviceCode) {
    userCodeLabel.setText(deviceCode.userCode());
    verificationUriHyperlink.setText(deviceCode.verificationUri());
    verificationUriComplete = deviceCode.verificationUriComplete();
    deviceCodePane.setVisible(true);
  }

  private void onLoginFailed(Throwable throwable) {
    if (loginService.getOwnUser() != null && loginService.getOwnPlayer() != null) {
      log.info("Previous login request failed but user is already logged in", throwable);
      return;
    }

    if (throwable instanceof SocketTimeoutException) {
      log.info("Login request timed out", throwable);
      notificationService.addImmediateWarnNotification("login.timeout");
    } else if (throwable instanceof LoginException loginException) {
      notificationService.addNotification(
          new ServerNotification(i18n.get("login.failed"), loginException.getMessage(), Severity.ERROR,
                                 List.of(new DismissAction(i18n))));
    } else if (throwable instanceof KnownLoginErrorException loginException) {
      notificationService.addImmediateErrorNotification(throwable, loginException.getI18nKey());
    } else {
      log.error("Could not log in", throwable);
      notificationService.addImmediateErrorNotification(throwable, "login.failed");
    }

    showLoginForm();
  }

  private void showLoginForm() {
    fxApplicationThreadExecutor.execute(() -> {
      loginFormPane.setVisible(true);
      loginProgressPane.setVisible(false);
      deviceCodePane.setVisible(false);
      loginButton.setVisible(true);
    });
  }

  private void showLoginProgress() {
    fxApplicationThreadExecutor.execute(() -> {
      loginFormPane.setVisible(false);
      loginProgressPane.setVisible(true);
      deviceCodePane.setVisible(false);
      loginButton.setVisible(false);
    });
  }

  public void onPlayOfflineButtonClicked() {
    gameRunner.startOffline();
  }

  @Override
  public Pane getRoot() {
    return loginRoot;
  }

  public void onMouseClicked(MouseEvent event) {
    if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
      serverConfigPane.setVisible(!serverConfigPane.isVisible());
    }
  }
}
