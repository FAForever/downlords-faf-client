package com.faforever.client.login;

import com.faforever.client.builders.ClientConfigurationBuilder;
import com.faforever.client.api.DeviceCodeResponse;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.fx.PlatformService;
import com.faforever.client.game.GameRunner;
import com.faforever.client.game.GameService;
import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsPosix;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.client.preferences.LoginPrefs;
import com.faforever.client.preferences.PreferencesService;
import com.faforever.client.test.FakeTestException;
import com.faforever.client.test.PlatformTest;
import com.faforever.client.update.ClientConfiguration;
import com.faforever.client.update.ClientUpdateService;
import com.faforever.client.update.DownloadUpdateTask;
import com.faforever.client.update.UpdateInfo;
import com.faforever.client.update.Version;
import com.faforever.client.user.LoginService;
import com.faforever.commons.api.dto.MeResult;
import com.faforever.commons.lobby.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Spy;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.testfx.util.WaitForAsyncUtils;
import reactor.core.publisher.Mono;
import reactor.test.publisher.TestPublisher;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class LoginControllerTest extends PlatformTest {

  private static final DeviceCodeResponse DEVICE_CODE = new DeviceCodeResponse("device", "USER-CODE",
                                                                               "https://verify.faforever.com",
                                                                               "https://verify.faforever.com?user_code=USER-CODE",
                                                                               600, 5);

  @InjectMocks
  private LoginController instance;
  @Spy
  private OperatingSystem operatingSystem = new OsPosix();
  @Mock
  private GameRunner gameRunner;
  @Mock
  private GameService gameService;
  @Mock
  private PreferencesService preferencesService;
  @Mock
  private NotificationService notificationService;
  @Mock
  private LoginService loginService;
  @Mock
  private PlatformService platformService;
  @Mock
  private I18n i18n;
  @Mock
  private ClientUpdateService clientUpdateService;

  @Spy
  private ClientProperties clientProperties;
  @Spy
  private DataPrefs dataPrefs;
  @Spy
  private LoginPrefs loginPrefs;

  @BeforeEach
  public void setUp() throws Exception {
    loadFxml("theme/login/login.fxml", param -> instance);
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginWithRefreshToken() {
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync())
        .thenReturn(CompletableFuture.completedFuture(ClientConfigurationBuilder.create().defaultValues().get()));
    when(loginService.loginWithRefreshToken()).thenReturn(Mono.never());
    String refreshToken = "asd";
    loginPrefs.setRefreshToken(refreshToken);
    runOnFxThreadAndWait(() -> reinitialize(instance));
    verify(loginService).loginWithRefreshToken();
    assertTrue(instance.loginProgressPane.isVisible());
    assertFalse(instance.loginFormPane.isVisible());
  }

  @Test
  public void testRegionIsKeptAndMovesTheAddresses() {
    ServerRegion russia = new ServerRegion("ru", "Russia");
    clientProperties.setRegions(List.of(russia));
    runOnFxThreadAndWait(() -> {
      reinitialize(instance);
      clientProperties.getApi().setBaseUrl("https://api.faforever.com");
      instance.regionComboBox.getSelectionModel().select(russia);
    });
    assertThat(loginPrefs.getRegion(), is("ru"));
    assertThat(clientProperties.getApi().getBaseUrl(), is("https://api.ru.faforever.com"));
    assertThat(instance.apiBaseUrlField.getText(), is("https://api.ru.faforever.com"));

    runOnFxThreadAndWait(() -> reinitialize(instance));
    assertThat(instance.regionComboBox.getValue(), is(russia));
    assertThat(clientProperties.getRegion(), is(russia));
  }

  @Test
  public void testRegionsOfTheConfigAreOfferedAndKeepTheSelection() {
    ServerRegion russia = new ServerRegion("ru", "Russia");
    ServerRegion kazakhstan = new ServerRegion("kz", "Kazakhstan");
    clientProperties.setRegions(List.of(russia));
    clientProperties.selectRegion("ru");
    loginPrefs.setRegion("ru");
    ClientConfiguration configuration = ClientConfigurationBuilder.create().defaultValues().get();
    configuration.setRegions(List.of(kazakhstan));
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(CompletableFuture.completedFuture(configuration));

    runOnFxThreadAndWait(() -> reinitialize(instance));

    assertThat(instance.regionComboBox.getItems(), is(List.of(ServerRegion.DIRECT, russia, kazakhstan)));
    assertThat(instance.regionComboBox.getValue(), is(russia));
    assertThat(loginPrefs.getRegion(), is("ru"));
    assertThat(clientProperties.getRegion(), is(russia));
  }

  @Test
  public void testLoginWaitsForTheConfigWithoutHoldingTheWindow() {
    CompletableFuture<ClientConfiguration> config = new CompletableFuture<>();
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(config);
    when(loginService.startDeviceLogin()).thenReturn(Mono.just(DEVICE_CODE));
    when(loginService.login(DEVICE_CODE)).thenReturn(Mono.empty());

    runOnFxThreadAndWait(() -> {
      reinitialize(instance);
      instance.onLoginButtonClicked();
      instance.onLoginButtonClicked();
    });
    assertTrue(instance.loginProgressPane.isVisible());
    verify(loginService, never()).startDeviceLogin();

    config.complete(ClientConfigurationBuilder.create().defaultValues().get());
    WaitForAsyncUtils.waitForFxEvents();
    verify(loginService).startDeviceLogin();
  }

  @Test
  public void testLoginClickDuringTheConfigReadLeavesTheSavedSignInAlone() {
    CompletableFuture<ClientConfiguration> config = new CompletableFuture<>();
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(config);
    when(loginService.loginWithRefreshToken()).thenReturn(Mono.never());
    loginPrefs.setRefreshToken("asd");

    runOnFxThreadAndWait(() -> {
      reinitialize(instance);
      instance.onLoginButtonClicked();
    });
    config.complete(ClientConfigurationBuilder.create().defaultValues().get());
    WaitForAsyncUtils.waitForFxEvents();
    verify(loginService).loginWithRefreshToken();
    verify(loginService, never()).startDeviceLogin();
  }

  @Test
  public void testLoginClickDuringTheConfigReadIsDroppedWhenAnUpdateIsRequired() {
    CompletableFuture<ClientConfiguration> config = new CompletableFuture<>();
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(config);

    runOnFxThreadAndWait(() -> {
      reinitialize(instance);
      instance.onLoginButtonClicked();
    });
    runOnFxThreadAndWait(() -> {
      try (MockedStatic<Version> mockedVersion = mockStatic(Version.class)) {
        mockedVersion.when(() -> Version.shouldUpdate(any(), anyString())).thenReturn(true);
        config.complete(ClientConfigurationBuilder.create().defaultValues().get());
      }
    });
    WaitForAsyncUtils.waitForFxEvents();

    verify(loginService, never()).startDeviceLogin();
    assertTrue(instance.loginErrorLabel.isVisible());
    assertFalse(instance.loginProgressPane.isVisible());
  }

  @Test
  public void testCancelWhileTheConfigIsRead() {
    CompletableFuture<ClientConfiguration> config = new CompletableFuture<>();
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(config);

    runOnFxThreadAndWait(() -> {
      reinitialize(instance);
      instance.onLoginButtonClicked();
      instance.onCancelLoginButtonClicked();
    });
    assertTrue(instance.loginFormPane.isVisible());
    assertFalse(instance.loginProgressPane.isVisible());

    config.complete(ClientConfigurationBuilder.create().defaultValues().get());
    WaitForAsyncUtils.waitForFxEvents();
    verify(loginService, never()).startDeviceLogin();
    // The config is still used
    assertThat(instance.environmentComboBox.getItems().size(), is(1));
  }

  @Test
  public void testCancelWhileTheConfigIsReadHoldsBackTheSavedSignIn() {
    CompletableFuture<ClientConfiguration> config = new CompletableFuture<>();
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(config);
    loginPrefs.setRefreshToken("asd");

    runOnFxThreadAndWait(() -> {
      reinitialize(instance);
      instance.onLoginButtonClicked();
      instance.onCancelLoginButtonClicked();
    });
    config.complete(ClientConfigurationBuilder.create().defaultValues().get());
    WaitForAsyncUtils.waitForFxEvents();

    verify(loginService, never()).loginWithRefreshToken();
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testCancelWhileTheBrowserIsOpenAndLogInAgain() throws Exception {
    TestPublisher<Void> firstLogin = TestPublisher.create();
    when(loginService.startDeviceLogin()).thenReturn(Mono.just(DEVICE_CODE));
    when(loginService.login(DEVICE_CODE)).thenReturn(firstLogin.mono()).thenReturn(Mono.empty());

    runOnFxThreadAndWait(() -> instance.onLoginButtonClicked());
    WaitForAsyncUtils.waitFor(5, TimeUnit.SECONDS, firstLogin::wasSubscribed);
    assertTrue(instance.deviceCodePane.isVisible());

    runOnFxThreadAndWait(() -> instance.onCancelLoginButtonClicked());
    firstLogin.assertCancelled();
    assertTrue(instance.loginFormPane.isVisible());
    assertTrue(instance.loginButton.isVisible());
    assertFalse(instance.loginProgressPane.isVisible());
    verify(notificationService, never()).addImmediateErrorNotification(any(), anyString());

    runOnFxThreadAndWait(() -> instance.onLoginButtonClicked());
    verify(loginService, timeout(5000).times(2)).login(DEVICE_CODE);
  }

  @Test
  public void testCancelTheSavedSignIn() {
    TestPublisher<Void> savedSignIn = TestPublisher.create();
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync())
        .thenReturn(CompletableFuture.completedFuture(ClientConfigurationBuilder.create().defaultValues().get()));
    when(loginService.loginWithRefreshToken()).thenReturn(savedSignIn.mono());
    loginPrefs.setRefreshToken("asd");

    runOnFxThreadAndWait(() -> reinitialize(instance));
    assertTrue(instance.loginProgressPane.isVisible());

    runOnFxThreadAndWait(() -> instance.onCancelLoginButtonClicked());
    savedSignIn.assertCancelled();
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginSucceeds() throws Exception {
    when(loginService.startDeviceLogin()).thenReturn(Mono.just(DEVICE_CODE));
    when(loginService.login(DEVICE_CODE)).thenReturn(Mono.empty());

    instance.onLoginButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(loginService).startDeviceLogin();
    verify(loginService).login(DEVICE_CODE);
    verify(platformService).showDocument(DEVICE_CODE.verificationUriComplete());
    assertThat(instance.userCodeLabel.getText(), is(DEVICE_CODE.userCode()));
    assertThat(instance.verificationUriHyperlink.getText(), is(DEVICE_CODE.verificationUri()));
    assertTrue(instance.loginProgressPane.isVisible());
    assertFalse(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginFails() throws Exception {
    when(loginService.startDeviceLogin()).thenReturn(Mono.just(DEVICE_CODE));
    when(loginService.login(DEVICE_CODE)).thenReturn(Mono.error(new FakeTestException()));

    instance.onLoginButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(loginService).login(DEVICE_CODE);
    verify(notificationService).addImmediateErrorNotification(any(), eq("login.failed"));
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginFailsToStart() throws Exception {
    when(loginService.startDeviceLogin()).thenReturn(Mono.error(new IllegalStateException("")));

    instance.onLoginButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(loginService, never()).login(any());
    verify(notificationService).addImmediateErrorNotification(any(), eq("login.failed"));
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginFailsKnownError() throws Exception {
    when(loginService.startDeviceLogin()).thenReturn(Mono.error(new KnownLoginErrorException("", "login.known")));

    instance.onLoginButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(notificationService).addImmediateErrorNotification(any(), eq("login.known"));
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginFailsTimeout() throws Exception {
    when(loginService.startDeviceLogin()).thenReturn(Mono.error(new SocketTimeoutException()));

    instance.onLoginButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(notificationService).addImmediateWarnNotification(eq("login.timeout"));
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginFailsTimeoutAlreadyLoggedIn() throws Exception {
    when(loginService.startDeviceLogin()).thenReturn(Mono.error(new SocketTimeoutException()));
    when(loginService.getOwnUser()).thenReturn(new MeResult());
    when(loginService.getOwnPlayer()).thenReturn(new Player(0, "junit", null, null, "US", Map.of(), Map.of(), null));

    instance.onLoginButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(notificationService, never()).addImmediateWarnNotification(eq("login.timeout"));
  }

  @Test
  @Disabled("Flaky test on github actions")
  public void testLoginRefreshFailsBadToken() {
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync())
        .thenReturn(CompletableFuture.completedFuture(ClientConfigurationBuilder.create().defaultValues().get()));
    loginPrefs.setRememberMe(true);
    loginPrefs.setRefreshToken("abc");
    when(loginService.loginWithRefreshToken()).thenReturn(Mono.error(
        WebClientResponseException.create(HttpStatus.BAD_REQUEST.value(), "", HttpHeaders.EMPTY, new byte[]{}, null)));
    runOnFxThreadAndWait(() -> reinitialize(instance));
    verify(loginService).loginWithRefreshToken();
    verify(notificationService, never()).addImmediateErrorNotification(any(), anyString());
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginRefreshFailsUnauthorized() {
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync())
        .thenReturn(CompletableFuture.completedFuture(ClientConfigurationBuilder.create().defaultValues().get()));
    loginPrefs.setRememberMe(true);
    loginPrefs.setRefreshToken("abc");
    when(loginService.loginWithRefreshToken()).thenReturn(Mono.error(
        WebClientResponseException.create(HttpStatus.UNAUTHORIZED.value(), "", HttpHeaders.EMPTY, new byte[]{}, null)));
    runOnFxThreadAndWait(() -> reinitialize(instance));
    verify(loginService).loginWithRefreshToken();
    verify(notificationService).addImmediateErrorNotification(any(), anyString());
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testLoginRefreshFails() {
    clientProperties.setUseRemotePreferences(true);
    when(preferencesService.getRemotePreferencesAsync())
        .thenReturn(CompletableFuture.completedFuture(ClientConfigurationBuilder.create().defaultValues().get()));
    loginPrefs.setRememberMe(true);
    loginPrefs.setRefreshToken("abc");
    when(loginService.loginWithRefreshToken()).thenReturn(Mono.error(new Exception("")));
    runOnFxThreadAndWait(() -> reinitialize(instance));
    verify(loginService).loginWithRefreshToken();
    assertFalse(instance.loginProgressPane.isVisible());
    assertTrue(instance.loginFormPane.isVisible());
  }

  @Test
  public void testInitializeWithNoMandatoryUpdate() throws Exception {
    UpdateInfo updateInfo = new UpdateInfo(null, null, null, 5, null, false);
    ClientConfiguration clientConfiguration = ClientConfigurationBuilder.create()
        .defaultValues()
        .latestRelease()
        .minimumVersion("2.1.2")
        .then()
        .get();

    when(clientUpdateService.getNewestUpdate()).thenReturn(CompletableFuture.completedFuture(updateInfo));
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(CompletableFuture.completedFuture(clientConfiguration));

    clientProperties.setUseRemotePreferences(true);

    assertThat(instance.loginErrorLabel.isVisible(), is(false));
    assertThat(instance.downloadUpdateButton.isVisible(), is(false));
    assertThat(instance.loginFormPane.isDisable(), is(false));

    runOnFxThreadAndWait(() -> {
      try (MockedStatic<Version> mockedVersion = mockStatic(Version.class)) {
        mockedVersion.when(Version::getCurrentVersion).thenReturn("2.2.0");
        mockedVersion.when(() -> Version.shouldUpdate(anyString(), anyString())).thenCallRealMethod();
        mockedVersion.when(() -> Version.removePrefix(anyString())).thenCallRealMethod();
        mockedVersion.when(() -> Version.followsSemverPattern(anyString())).thenCallRealMethod();
        reinitialize(instance);
      }
    });

    assertThat(instance.loginErrorLabel.isVisible(), is(false));
    assertThat(instance.downloadUpdateButton.isVisible(), is(false));
    assertThat(instance.loginFormPane.isDisable(), is(false));

    verify(clientUpdateService, atLeastOnce()).getNewestUpdate();
  }


  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void testInitializeWithMandatoryUpdateWithAutoLogin(boolean supportsUpdateInstall) throws Exception {
    UpdateInfo updateInfo = new UpdateInfo(null, null, null, 5, null, false);
    ClientConfiguration clientConfiguration = ClientConfigurationBuilder.create()
        .defaultValues()
        .latestRelease()
        .minimumVersion("2.1.2")
        .then()
        .get();

    loginPrefs.setRememberMe(true);
    loginPrefs.setRefreshToken("abc");

    when(operatingSystem.supportsUpdateInstall()).thenReturn(supportsUpdateInstall);
    when(clientUpdateService.getNewestUpdate()).thenReturn(CompletableFuture.completedFuture(updateInfo));
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(CompletableFuture.completedFuture(clientConfiguration));

    clientProperties.setUseRemotePreferences(true);

    assertThat(instance.loginErrorLabel.isVisible(), is(false));
    assertThat(instance.downloadUpdateButton.isVisible(), is(false));
    assertThat(instance.loginFormPane.isDisable(), is(false));

    runOnFxThreadAndWait(() -> {
      try (MockedStatic<Version> mockedVersion = mockStatic(Version.class)) {
        mockedVersion.when(Version::getCurrentVersion).thenReturn("1.2.0");
        mockedVersion.when(() -> Version.shouldUpdate(anyString(), anyString())).thenCallRealMethod();
        mockedVersion.when(() -> Version.removePrefix(anyString())).thenCallRealMethod();
        mockedVersion.when(() -> Version.followsSemverPattern(anyString())).thenCallRealMethod();
        reinitialize(instance);
      }
    });

    assertThat(instance.loginErrorLabel.isVisible(), is(true));
    assertThat(instance.downloadUpdateButton.isVisible(), is(supportsUpdateInstall));
    assertThat(instance.loginFormPane.isDisable(), is(true));

    verify(clientUpdateService, atLeastOnce()).getNewestUpdate();
    verify(i18n).get("login.clientTooOldError", "1.2.0", "2.1.2");
    verify(loginService, never()).loginWithRefreshToken();
    verify(loginService, never()).login(any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  public void testInitializeWithMandatoryUpdateNoAutoLogin(boolean supportsUpdateInstall) throws Exception {
    UpdateInfo updateInfo = new UpdateInfo(null, null, null, 5, null, false);
    ClientConfiguration clientConfiguration = ClientConfigurationBuilder.create()
        .defaultValues()
        .latestRelease()
        .minimumVersion("2.1.2")
        .then()
        .get();

    when(operatingSystem.supportsUpdateInstall()).thenReturn(supportsUpdateInstall);
    when(clientUpdateService.getNewestUpdate()).thenReturn(CompletableFuture.completedFuture(updateInfo));
    when(preferencesService.getRemotePreferencesAsync()).thenReturn(CompletableFuture.completedFuture(clientConfiguration));

    clientProperties.setUseRemotePreferences(true);

    assertThat(instance.loginErrorLabel.isVisible(), is(false));
    assertThat(instance.downloadUpdateButton.isVisible(), is(false));
    assertThat(instance.loginFormPane.isDisable(), is(false));

    runOnFxThreadAndWait(() -> {
      try (MockedStatic<Version> mockedVersion = mockStatic(Version.class)) {
        mockedVersion.when(Version::getCurrentVersion).thenReturn("1.2.0");
        mockedVersion.when(() -> Version.shouldUpdate(anyString(), anyString())).thenCallRealMethod();
        mockedVersion.when(() -> Version.removePrefix(anyString())).thenCallRealMethod();
        mockedVersion.when(() -> Version.followsSemverPattern(anyString())).thenCallRealMethod();
        reinitialize(instance);
      }
    });

    assertThat(instance.loginErrorLabel.isVisible(), is(true));
    assertThat(instance.downloadUpdateButton.isVisible(), is(supportsUpdateInstall));
    assertThat(instance.loginFormPane.isDisable(), is(true));

    verify(clientUpdateService, atLeastOnce()).getNewestUpdate();
    verify(i18n).get("login.clientTooOldError", "1.2.0", "2.1.2");
    verify(loginService, never()).loginWithRefreshToken();
    verify(loginService, never()).login(any());
  }

  @Test
  public void testOnDownloadUpdateButtonClicked() {
    UpdateInfo updateInfo = new UpdateInfo(null, null, null, 5, null, false);
    DownloadUpdateTask downloadUpdateTask = new DownloadUpdateTask(i18n, dataPrefs, clientProperties);
    when(clientUpdateService.downloadAndInstallInBackground(updateInfo)).thenReturn(downloadUpdateTask);

    ReflectionTestUtils.setField(instance, "updateInfoFuture", CompletableFuture.completedFuture(updateInfo));

    instance.onDownloadUpdateButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(i18n, atLeastOnce()).get("login.button.downloadPreparing");
    verify(clientUpdateService, atLeastOnce()).downloadAndInstallInBackground(updateInfo);
  }

  @Test
  public void testRequiredUpdateCanBeTriedAgainAfterAFailure() {
    UpdateInfo updateInfo = new UpdateInfo(null, null, null, 5, null, false);
    DownloadUpdateTask failingTask = new DownloadUpdateTask(i18n, dataPrefs, clientProperties);
    when(clientUpdateService.downloadAndInstallInBackground(updateInfo)).thenReturn(failingTask);
    ReflectionTestUtils.setField(instance, "updateInfoFuture", CompletableFuture.completedFuture(updateInfo));

    runOnFxThreadAndWait(() -> instance.onDownloadUpdateButtonClicked());
    assertTrue(instance.downloadUpdateButton.isDisable());

    failingTask.getFuture().completeExceptionally(new FakeTestException());
    WaitForAsyncUtils.waitForFxEvents();
    assertFalse(instance.downloadUpdateButton.isDisable());
    assertFalse(instance.downloadUpdateButton.textProperty().isBound());
  }

  @Test
  public void testOnPlayOfflineButtonClicked() throws Exception {
    instance.onPlayOfflineButtonClicked();
    WaitForAsyncUtils.waitForFxEvents();

    verify(gameRunner).startOffline();
  }
}
