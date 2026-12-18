package com.faforever.client.fa.relay.ice;

import com.faforever.client.config.CacheNames;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.fa.RebuiltEngineExecutable;
import com.faforever.client.fa.TestExecutables;
import com.faforever.client.os.OperatingSystem;
import com.faforever.client.os.OsMac;
import com.faforever.client.os.OsPosix;
import com.faforever.client.os.OsWindows;
import com.faforever.client.preferences.DataPrefs;
import com.faforever.client.preferences.ForgedAlliancePrefs;
import com.faforever.client.preferences.IceAdapterType;
import com.faforever.client.task.TaskService;
import com.faforever.client.test.ServiceTest;
import com.faforever.client.update.Version;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static com.faforever.client.preferences.PreferencesService.FORGED_ALLIANCE_EXE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class IceServiceTest extends ServiceTest {

  @TempDir
  public Path tempDirectory;

  @Mock
  private TaskService taskService;
  @Mock
  private ObjectFactory<DownloadIceAdapterTask> downloadIceAdapterTaskFactory;
  @Mock
  private DownloadIceAdapterTask downloadIceAdapterTask;

  private MockWebServer mockGitHub;
  private ClientProperties clientProperties;
  private DataPrefs dataPrefs;
  private ForgedAlliancePrefs forgedAlliancePrefs;
  private IceService instance;

  @BeforeEach
  public void setUp() throws Exception {
    mockGitHub = new MockWebServer();
    mockGitHub.start();

    clientProperties = new ClientProperties();
    clientProperties.getIceAdapter()
                    .setQueryLatestVersionUrl(
                        String.format("http://localhost:%s/releases/latest", mockGitHub.getPort()));
    clientProperties.getIceAdapter()
                    .setQueryReleasesUrl(String.format("http://localhost:%s/releases", mockGitHub.getPort()));
    clientProperties.getJuiceIceAdapter()
                    .setQueryLatestVersionUrl(
                        String.format("http://localhost:%s/juice/releases/latest", mockGitHub.getPort()));
    clientProperties.getJuiceIceAdapter()
                    .setQueryReleasesUrl(String.format("http://localhost:%s/juice/releases", mockGitHub.getPort()));
    clientProperties.getJuiceIceAdapter()
                    .setWindowsDownloadUrlFormats(List.of("https://example.com/juice-%1$s-windows.exe"));
    clientProperties.getJuiceIceAdapter()
                    .setLinuxDownloadUrlFormats(List.of("https://example.com/juice-%1$s-linux"));

    dataPrefs = new DataPrefs();
    dataPrefs.setBaseDataDirectory(tempDirectory);

    forgedAlliancePrefs = new ForgedAlliancePrefs();

    instance = new IceService(clientProperties, dataPrefs, forgedAlliancePrefs, new OsWindows(), taskService,
                              WebClient.builder().build(), downloadIceAdapterTaskFactory);
  }

  @AfterEach
  public void tearDown() throws Exception {
    mockGitHub.shutdown();
  }

  @Test
  public void testBuiltInIsEffectiveWithAnExeThatRunsItsOwnNetwork() throws Exception {
    Files.createDirectories(dataPrefs.getBinDirectory());
    TestExecutables.write(dataPrefs.getBinDirectory().resolve(FORGED_ALLIANCE_EXE), true,
                          RebuiltEngineExecutable.BUILT_IN_NETWORK_GPGNET);
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);

    assertEquals(IceAdapterType.BUILT_IN, instance.getEffectiveIceAdapterType());
  }

  @Test
  public void testBuiltInFallsBackToJavaWithAnExeThatCantRunItsOwnNetwork() throws Exception {
    Files.createDirectories(dataPrefs.getBinDirectory());
    TestExecutables.write(dataPrefs.getBinDirectory().resolve(FORGED_ALLIANCE_EXE), true, null);
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);

    assertEquals(IceAdapterType.JAVA, instance.getEffectiveIceAdapterType());
  }

  @Test
  public void testAReleaseQueryThatDoesntAnswerFallsBackToTheLocalAdapter() throws Exception {
    // The port takes the connection but never answers.
    try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      clientProperties.getIceAdapter()
                      .setQueryLatestVersionUrl("http://127.0.0.1:" + silent.getLocalPort() + "/releases/latest");
      Path localAdapter = dataPrefs.getIceAdapterDirectory().resolve("faf-ice-adapter-3.3.14.jar");
      Files.createDirectories(localAdapter.getParent());
      Files.createFile(localAdapter);
      instance.releaseQueryTimeout = Duration.ofMillis(300);

      StepVerifier.create(instance.getNewestIceAdapter(false))
                  .expectNext(localAdapter)
                  .expectComplete()
                  .verify(Duration.ofSeconds(10));
    }
  }

  @Test
  public void testBuiltInFallsBackToJavaWithoutAnExe() {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.BUILT_IN);

    assertEquals(IceAdapterType.JAVA, instance.getEffectiveIceAdapterType());
  }

  private void prepareLatestReleaseResponse(String tagName) {
    mockGitHub.enqueue(new MockResponse().setBody(String.format("{\"tag_name\":\"%s\"}", tagName))
                                         .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE));
  }

  private void prepareReleasesResponse(String... tagNames) {
    String body = Arrays.stream(tagNames)
                        .map(tagName -> String.format("{\"tag_name\":\"%s\"}", tagName))
                        .collect(Collectors.joining(",", "[", "]"));
    mockGitHub.enqueue(new MockResponse().setBody(body).addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE));
  }

  private void prepareErrorResponse() {
    mockGitHub.enqueue(new MockResponse().setResponseCode(403));
  }

  private void prepareDownloadTask() {
    when(downloadIceAdapterTaskFactory.getObject()).thenReturn(downloadIceAdapterTask);
    when(downloadIceAdapterTask.getMono()).thenReturn(Mono.empty());
    when(taskService.submitTask(downloadIceAdapterTask)).thenReturn(downloadIceAdapterTask);
  }

  private Path createLocalIceAdapterJar(String version) throws Exception {
    Path iceAdapterJar = instance.getIceAdapterJarPath(version);
    Files.createDirectories(iceAdapterJar.getParent());
    return Files.createFile(iceAdapterJar);
  }

  @Test
  public void testGetIceAdapterJarPath() {
    assertEquals(tempDirectory.resolve(DataPrefs.ICE_ADAPTER_SUB_DIRECTORY).resolve("faf-ice-adapter-3.3.14.jar"),
                 instance.getIceAdapterJarPath("3.3.14"));
  }

  @Test
  public void testQueryLatestVersion() {
    prepareLatestReleaseResponse("3.3.14");

    StepVerifier.create(instance.queryLatestVersion()).expectNext("3.3.14").verifyComplete();
  }

  @Test
  public void testQueryLatestVersionIncludingPreReleasesReturnsHighestVersion() throws Exception {
    prepareReleasesResponse("3.3.14", "3.4.0-rc1", "3.3.15");

    StepVerifier.create(instance.queryLatestVersionIncludingPreReleases()).expectNext("3.4.0-rc1").verifyComplete();
    assertEquals("/releases", mockGitHub.takeRequest().getPath());
  }

  @Test
  public void testQueryLatestVersionIncludingPreReleasesPrefersFinalOverPreRelease() {
    prepareReleasesResponse("3.4.0-rc1", "3.4.0");

    StepVerifier.create(instance.queryLatestVersionIncludingPreReleases()).expectNext("3.4.0").verifyComplete();
  }

  @Test
  public void testQueryLatestVersionIncludingPreReleasesWithNoReleasesFails() {
    prepareReleasesResponse();

    StepVerifier.create(instance.queryLatestVersionIncludingPreReleases())
                .expectError(IllegalStateException.class)
                .verify();
  }

  @Test
  public void testGetNewestIceAdapterWithPreReleaseDownloadsPreRelease() throws Exception {
    prepareReleasesResponse("3.3.14", "3.4.0-rc1");
    prepareDownloadTask();

    StepVerifier.create(instance.getNewestIceAdapter(true))
                .expectNext(instance.getIceAdapterJarPath("3.4.0-rc1"))
                .verifyComplete();

    assertEquals("/releases", mockGitHub.takeRequest().getPath());
    verify(downloadIceAdapterTask).setVersion("3.4.0-rc1");
  }

  @Test
  public void testGetNewestIceAdapterWithoutPreReleaseQueriesLatestRelease() throws Exception {
    prepareLatestReleaseResponse("3.3.14");
    prepareDownloadTask();

    StepVerifier.create(instance.getNewestIceAdapter(false))
                .expectNext(instance.getIceAdapterJarPath("3.3.14"))
                .verifyComplete();

    assertEquals("/releases/latest", mockGitHub.takeRequest().getPath());
  }

  @Test
  public void testGetNewestIceAdapterDownloadsLatestVersion() {
    prepareLatestReleaseResponse("3.3.14");
    prepareDownloadTask();

    StepVerifier.create(instance.getNewestIceAdapter(false))
                .expectNext(instance.getIceAdapterJarPath("3.3.14"))
                .verifyComplete();

    verify(downloadIceAdapterTask).setVersion("3.3.14");
    verify(downloadIceAdapterTask).setTargetFile(instance.getIceAdapterJarPath("3.3.14"));
  }

  @Test
  public void testGetNewestIceAdapterUsesExistingLatestVersion() throws Exception {
    prepareLatestReleaseResponse("3.3.14");
    Path iceAdapterJar = createLocalIceAdapterJar("3.3.14");

    StepVerifier.create(instance.getNewestIceAdapter(false)).expectNext(iceAdapterJar).verifyComplete();

    verify(downloadIceAdapterTaskFactory, never()).getObject();
    verify(taskService, never()).submitTask(any());
  }

  @Test
  public void testGetNewestIceAdapterFallsBackToNewestLocalJar() throws Exception {
    prepareErrorResponse();
    createLocalIceAdapterJar("3.3.9");
    Path newestJar = createLocalIceAdapterJar("3.3.14");

    StepVerifier.create(instance.getNewestIceAdapter(false)).expectNext(newestJar).verifyComplete();

    verify(taskService, never()).submitTask(any());
  }

  @Test
  public void testGetNewestIceAdapterFailsWithoutLocalJar() {
    prepareErrorResponse();

    StepVerifier.create(instance.getNewestIceAdapter(false)).verifyError();
  }

  @Test
  public void testFindNewestLocalIceAdapterJarWithoutDirectory() {
    assertEquals(Optional.empty(), instance.findNewestLocalIceAdapterJar());
  }

  @Test
  public void testFindNewestLocalIceAdapterJarIgnoresOtherFiles() throws Exception {
    Path iceAdapterJar = createLocalIceAdapterJar("3.3.14");
    Files.createFile(iceAdapterJar.resolveSibling("ice-adapter12345.tmp"));

    assertEquals(Optional.of(iceAdapterJar), instance.findNewestLocalIceAdapterJar());
  }

  @Test
  public void testGetAotCachePathIsBoundToIceAdapterClientAndJvmVersion() {
    Path aotCache = instance.getAotCachePath(instance.getIceAdapterJarPath("3.3.14"));

    String jvmVersion = Runtime.version().toString().replaceAll("[^A-Za-z0-9._-]", "_");
    assertEquals(instance.getIceAdapterJarPath("3.3.14").toAbsolutePath().getParent(), aotCache.getParent());
    assertEquals("faf-ice-adapter-3.3.14-client-" + Version.getCurrentVersion() + "-jvm-" + jvmVersion + ".aot",
                 aotCache.getFileName().toString());
  }

  @Test
  public void testGetAotCachePathDiffersBetweenIceAdapterVersions() {
    assertNotEquals(instance.getAotCachePath(instance.getIceAdapterJarPath("3.3.14")),
                    instance.getAotCachePath(instance.getIceAdapterJarPath("3.4.0-rc1")));
  }

  @Test
  public void testDeleteStaleAotCaches() throws Exception {
    Path iceAdapterJar = createLocalIceAdapterJar("3.3.14");
    Path currentAotCache = Files.createFile(instance.getAotCachePath(iceAdapterJar));
    Path currentTraining = Files.createFile(
        currentAotCache.resolveSibling(currentAotCache.getFileName() + ".1.training"));
    Path staleAotCache = Files.createFile(iceAdapterJar.resolveSibling("faf-ice-adapter-3.3.9-client-1.0.0.aot"));
    Path staleTraining = Files.createFile(
        iceAdapterJar.resolveSibling("faf-ice-adapter-3.3.9-client-1.0.0.aot.2.training"));
    Path otherFile = Files.createFile(iceAdapterJar.resolveSibling("other.aot"));

    instance.deleteStaleAotCaches(currentAotCache);

    assertTrue(Files.exists(currentAotCache));
    assertTrue(Files.exists(currentTraining));
    assertTrue(Files.exists(iceAdapterJar));
    assertTrue(Files.exists(otherFile));
    assertFalse(Files.exists(staleAotCache));
    assertFalse(Files.exists(staleTraining));
  }

  @Test
  public void testNewAotTrainingOutputIsUniqueAndRemovesLeftovers() throws Exception {
    Path iceAdapterJar = createLocalIceAdapterJar("3.3.14");
    Path aotCache = instance.getAotCachePath(iceAdapterJar);
    Path leftover = Files.createFile(aotCache.resolveSibling(aotCache.getFileName() + ".old.training"));
    Path otherCache = Files.createFile(iceAdapterJar.resolveSibling("faf-ice-adapter-3.3.9-client-1.0.0.aot"));

    Path first = instance.newAotTrainingOutput(aotCache);
    Path second = instance.newAotTrainingOutput(aotCache);

    assertNotEquals(first, second);
    assertEquals(aotCache.getParent(), first.getParent());
    assertTrue(first.getFileName().toString().startsWith(aotCache.getFileName() + "."));
    assertTrue(first.getFileName().toString().endsWith(".training"));
    assertFalse(Files.exists(leftover));
    assertTrue(Files.exists(otherCache));
  }

  @Test
  public void testGetNewestJuiceIceAdapterWindows() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.JUICE);
    prepareLatestReleaseResponse("v0.2.0");
    Path expectedBinary = dataPrefs.getIceAdapterDirectory().resolve("juice-ice-adapter-v0.2.0-windows.exe");
    when(downloadIceAdapterTaskFactory.getObject()).thenReturn(downloadIceAdapterTask);
    when(taskService.submitTask(downloadIceAdapterTask)).thenReturn(downloadIceAdapterTask);
    when(downloadIceAdapterTask.getMono()).thenReturn(Mono.empty());

    StepVerifier.create(instance.getNewestIceAdapter(false))
                .expectNext(expectedBinary)
                .verifyComplete();

    verify(downloadIceAdapterTask).setVersion("v0.2.0");
    verify(downloadIceAdapterTask).setTargetFile(expectedBinary);
    verify(downloadIceAdapterTask).setDownloadUrlFormats(clientProperties.getJuiceIceAdapter().getWindowsDownloadUrlFormats());
    verify(downloadIceAdapterTask).setExecutable(false);
  }

  @Test
  public void testGetNewestJuiceIceAdapterLinux() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.JUICE);
    IceService linuxService = new IceService(clientProperties, dataPrefs, forgedAlliancePrefs, new OsPosix(), taskService,
                                             WebClient.builder().build(), downloadIceAdapterTaskFactory);
    prepareLatestReleaseResponse("v0.2.0");
    Path expectedBinary = dataPrefs.getIceAdapterDirectory().resolve("juice-ice-adapter-v0.2.0-linux");
    when(downloadIceAdapterTaskFactory.getObject()).thenReturn(downloadIceAdapterTask);
    when(taskService.submitTask(downloadIceAdapterTask)).thenReturn(downloadIceAdapterTask);
    when(downloadIceAdapterTask.getMono()).thenReturn(Mono.empty());

    StepVerifier.create(linuxService.getNewestIceAdapter(false))
                .expectNext(expectedBinary)
                .verifyComplete();

    verify(downloadIceAdapterTask).setExecutable(true);
    verify(downloadIceAdapterTask).setDownloadUrlFormats(clientProperties.getJuiceIceAdapter().getLinuxDownloadUrlFormats());
  }

  @Test
  public void testGetNewestJuiceIceAdapterFallsBackToJavaOnMac() throws Exception {
    forgedAlliancePrefs.setIceAdapterType(IceAdapterType.JUICE);
    IceService macService = new IceService(clientProperties, dataPrefs, forgedAlliancePrefs, new OsMac(), taskService,
                                           WebClient.builder().build(), downloadIceAdapterTaskFactory);
    assertFalse(macService.isJuiceSupported());
    prepareLatestReleaseResponse("3.3.14");
    Path expectedJar = dataPrefs.getIceAdapterDirectory().resolve("faf-ice-adapter-3.3.14.jar");
    Files.createDirectories(expectedJar.getParent());
    Files.createFile(expectedJar);

    StepVerifier.create(macService.getNewestIceAdapter(false))
                .expectNext(expectedJar)
                .verifyComplete();
  }

  @Test
  public void testGetNewestIceAdapterCacheKeySeparatesAdapterTypes() throws Exception {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.register(TestCacheConfig.class);
      context.registerBean(IceService.class, () -> instance);
      context.refresh();

      IceService proxied = context.getBean(IceService.class);
      Path javaJar = createLocalIceAdapterJar("3.3.14");
      prepareLatestReleaseResponse("3.3.14");
      StepVerifier.create(proxied.getNewestIceAdapter(false))
                  .expectNext(javaJar)
                  .verifyComplete();

      forgedAlliancePrefs.setIceAdapterType(IceAdapterType.JUICE);
      Path juiceBinary = dataPrefs.getIceAdapterDirectory().resolve("juice-ice-adapter-v0.2.0-windows.exe");
      Files.createDirectories(juiceBinary.getParent());
      Files.createFile(juiceBinary);
      prepareLatestReleaseResponse("v0.2.0");

      StepVerifier.create(proxied.getNewestIceAdapter(false))
                  .expectNext(juiceBinary)
                  .verifyComplete();

      var cache = context.getBean(CacheManager.class).getCache(CacheNames.ICE_ADAPTER);
      assertTrue(cache != null && cache.get("JAVA:false") != null && cache.get("JUICE:false") != null);
    }
  }

  @Configuration
  @EnableCaching
  static class TestCacheConfig {
    @Bean
    CacheManager cacheManager() {
      SimpleCacheManager manager = new SimpleCacheManager();
      manager.setCaches(List.of(new ConcurrentMapCache(CacheNames.ICE_ADAPTER)));
      return manager;
    }
  }
}
