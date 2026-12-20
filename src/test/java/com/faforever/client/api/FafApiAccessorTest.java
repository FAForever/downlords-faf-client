package com.faforever.client.api;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ClientProperties.Api;
import com.faforever.client.config.JsonApiConfig;
import com.faforever.client.domain.api.ReplayReview;
import com.faforever.client.mapstruct.MapperSetup;
import com.faforever.client.mapstruct.ReviewMapper;
import com.faforever.client.test.ServiceTest;
import com.faforever.commons.api.dto.ApiException;
import com.faforever.commons.api.dto.Game;
import com.faforever.commons.api.dto.GameReview;
import com.faforever.commons.api.dto.MeResult;
import com.faforever.commons.api.elide.ElideNavigator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.jasminb.jsonapi.JSONAPIDocument;
import com.github.jasminb.jsonapi.ResourceConverter;
import com.github.jasminb.jsonapi.models.errors.Error;
import com.github.rutledgepaulv.qbuilders.builders.QBuilder;
import com.github.rutledgepaulv.qbuilders.visitors.RSQLVisitor;
import io.netty.resolver.DefaultAddressResolverGroup;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.instancio.Instancio;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mapstruct.factory.Mappers;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.testfx.util.WaitForAsyncUtils;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import static com.faforever.commons.api.elide.ElideNavigator.qBuilder;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class FafApiAccessorTest extends ServiceTest {

  private FafApiAccessor instance;

  @TempDir
  public Path tempDirectory;
  private ClientProperties clientProperties;
  private ResourceConverter resourceConverter;
  private MockWebServer mockApi;

  @Spy
  private ReviewMapper reviewMapper = Mappers.getMapper(ReviewMapper.class);

  @AfterEach
  public void killServer() throws IOException {
    mockApi.shutdown();
  }

  @BeforeEach
  public void setUp() throws Exception {
    mockApi = new MockWebServer();
    mockApi.start();

    MapperSetup.injectMappers(reviewMapper);
    ObjectMapper objectMapper = new ObjectMapper();
    objectMapper.registerModule(new JavaTimeModule());
    resourceConverter = new JsonApiConfig().resourceConverter(objectMapper);
    JsonApiReader jsonApiReader = new JsonApiReader(resourceConverter);
    JsonApiWriter jsonApiWriter = new JsonApiWriter(resourceConverter);
    HttpClient httpClient = HttpClient.create().resolver(DefaultAddressResolverGroup.INSTANCE);
    ReactorClientHttpConnector clientHttpConnector = new ReactorClientHttpConnector(httpClient);

    WebClient webClient = WebClient.builder()
        .baseUrl(String.format("http://localhost:%s", mockApi.getPort()))
        .clientConnector(clientHttpConnector)
        .codecs(clientCodecConfigurer -> {
          clientCodecConfigurer.customCodecs().register(jsonApiReader);
          clientCodecConfigurer.customCodecs().register(jsonApiWriter);
        }).build();

    clientProperties = new ClientProperties();
    Api api = clientProperties.getApi();
    api.setMaxPageSize(100);
    api.setRetryBackoffSeconds(0);
    instance = new FafApiAccessor(clientProperties, () -> webClient);
    instance.afterPropertiesSet();
    instance.authorize();
  }

  private void prepareJsonApiResponse(Object object) throws Exception {
    byte[] serializedObject;
    if (object instanceof Iterable) {
      serializedObject = resourceConverter.writeDocumentCollection(new JSONAPIDocument<Iterable<?>>((Iterable<?>) object));
    } else if (object instanceof JSONAPIDocument) {
      serializedObject = resourceConverter.writeDocument((JSONAPIDocument<?>) object);
    } else {
      serializedObject = resourceConverter.writeDocument(new JSONAPIDocument<>(object));
    }
    mockApi.enqueue(new MockResponse()
        .setBody(new String(serializedObject))
        .addHeader("Content-Type", "application/vnd.api+json;charset=utf-8"));
  }

  private void prepareJsonApiErrorResponse(List<Error> errors, int responseCode) throws Exception {
    byte[] serializedObject = resourceConverter.writeDocument(JSONAPIDocument.createErrorDocument(errors));
    mockApi.enqueue(new MockResponse()
        .setResponseCode(responseCode)
        .setBody(new String(serializedObject))
        .addHeader("Content-Type", "application/vnd.api+json;charset=utf-8"));
  }

  private void prepareErrorResponse(int statusCode) throws Exception {
    mockApi.enqueue(new MockResponse().setResponseCode(statusCode));
  }

  private void prepareVoidResponse() throws Exception {
    mockApi.enqueue(new MockResponse());
  }

  @Test
  public void testReset() {
    instance.reset();
    RuntimeException exception = assertThrows(RuntimeException.class, () -> WaitForAsyncUtils.waitForAsync(1000, () -> instance.getMe()));
    assertEquals(TimeoutException.class, exception.getCause().getClass());
  }

  @Test
  public void testGetMaxPageSize() {
    assertEquals(100, instance.getMaxPageSize());
  }

  @Test
  public void testUploadFile() throws Exception {
    Path tempFile = Files.createFile(tempDirectory.resolve("temp"));
    prepareVoidResponse();
    StepVerifier.create(instance.uploadFile("/", tempFile, (written, total) -> {
    }, Map.of())).verifyComplete();
  }

  @Test
  public void testPost() throws Exception {
    ReplayReview reviewBean = Instancio.create(ReplayReview.class);
    GameReview review = reviewMapper.map(reviewBean);

    prepareJsonApiResponse(review);
    StepVerifier.create(instance.post(ElideNavigator.of(GameReview.class).collection(), review))
        .expectNext(review)
        .verifyComplete();
  }

  @Test
  public void testPatch() throws Exception {
    ReplayReview reviewBean = Instancio.create(ReplayReview.class);
    GameReview review = reviewMapper.map(reviewBean);

    prepareVoidResponse();
    StepVerifier.create(instance.patch(ElideNavigator.of(review), review))
        .verifyComplete();
  }

  @Test
  public void testDelete() throws Exception {
    ReplayReview reviewBean = Instancio.create(ReplayReview.class);
    GameReview review = reviewMapper.map(reviewBean);

    prepareVoidResponse();
    StepVerifier.create(instance.delete(ElideNavigator.of(review)))
        .verifyComplete();
  }

  @Test
  public void testGetOne() throws Exception {
    ReplayReview reviewBean = Instancio.create(ReplayReview.class);
    GameReview review = reviewMapper.map(reviewBean);

    prepareJsonApiResponse(review);
    StepVerifier.create(instance.getOne(ElideNavigator.of(review)))
        .expectNext(review)
        .verifyComplete();
  }

  @Test
  public void testGetMe() throws Exception {
    MeResult meResult = new MeResult().setId("0");
    prepareJsonApiResponse(meResult);

    StepVerifier.create(instance.getMe())
        .expectNext(meResult)
        .verifyComplete();
  }

  @Test
  public void testGetAllNoNavigator() throws Exception {
    ReplayReview reviewBean = Instancio.create(ReplayReview.class);
    GameReview review = reviewMapper.map(reviewBean);

    prepareJsonApiResponse(List.of(review));
    StepVerifier.create(instance.getAll(GameReview.class, "/data/gameReview", 1, Map.of("param", "test")))
        .expectNext(review)
        .verifyComplete();
    HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();

    assertEquals("1", requestedUrl.queryParameter("page[size]"));
    assertEquals("1", requestedUrl.queryParameter("page[number]"));
    assertEquals("test", requestedUrl.queryParameter("param"));
  }

  @Test
  public void testGetAllNavigatorEnrichment() throws Exception {
    FafApiAccessor.FILTERS.forEach((clazz, filters) -> {
      try {
        prepareJsonApiResponse(List.of());

        StepVerifier.create(instance.getAll(ElideNavigator.of(clazz).collection()))
            .verifyComplete();

        HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();
        assertThat(requestedUrl.queryParameter("filter"), containsString((String) new QBuilder().and(filters).query(new RSQLVisitor())));
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });

    FafApiAccessor.INCLUDES.forEach((clazz, includes) -> {
      try {
        prepareJsonApiResponse(List.of());

        StepVerifier.create(instance.getAll(ElideNavigator.of(clazz).collection()))
            .verifyComplete();

        HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();

        includes.forEach(include -> assertThat(requestedUrl.queryParameter("include"), containsString(include)));
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void testGetAllWithPageCountNavigatorEnrichment() throws Exception {
    FafApiAccessor.FILTERS.forEach((clazz, filters) -> {
      try {
        prepareJsonApiResponse(List.of());

        StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(clazz).collection()))
            .expectNextCount(1)
            .verifyComplete();

        HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();
        assertThat(requestedUrl.queryParameter("filter"), containsString((String) new QBuilder().and(filters).query(new RSQLVisitor())));
        assertThat(requestedUrl.query(), containsString("page[totals]"));
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });

    FafApiAccessor.INCLUDES.forEach((clazz, includes) -> {
      try {
        prepareJsonApiResponse(List.of());

        StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(clazz).collection()))
            .expectNextCount(1)
            .verifyComplete();

        HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();

        includes.forEach(include -> assertThat(requestedUrl.queryParameter("include"), containsString(include)));
        assertThat(requestedUrl.query(), containsString("page[totals]"));
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void testGetAllWithCustomFilter() throws Exception {
    prepareJsonApiResponse(List.of());

    StepVerifier.create(instance.getAll(ElideNavigator.of(Game.class).collection(), "MyVeryOwnFilter"))
        .verifyComplete();

    HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();
    assertThat(requestedUrl.queryParameter("filter"), containsString("MyVeryOwnFilter"));

    prepareJsonApiResponse(List.of());

    StepVerifier.create(
                    instance.getAll(ElideNavigator.of(Game.class).collection().setFilter(qBuilder().intNum("test").eq(1)),
                                    "MyVeryOwnFilter"))
        .verifyComplete();

    requestedUrl = mockApi.takeRequest().getRequestUrl();
    assertThat(requestedUrl.queryParameter("filter"), containsString("MyVeryOwnFilter"));
  }

  @Test
  public void testGetAllWithPageTotalWithCustomFilter() throws Exception {
    prepareJsonApiResponse(List.of());

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection(), "MyVeryOwnFilter"))
        .expectNextCount(1)
        .verifyComplete();

    HttpUrl requestedUrl = mockApi.takeRequest().getRequestUrl();
    assertThat(requestedUrl.queryParameter("filter"), containsString("MyVeryOwnFilter"));
  }

  @Test
  public void testGetAllBadRequest() throws Exception {
    Error error = new Error();
    error.setId("0");
    error.setStatus("test");
    error.setCode("400");
    prepareJsonApiErrorResponse(List.of(error), 400);

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection()))
        .verifyError(ApiException.class);
  }

  @Test
  public void test422Error() throws Exception {
    Error error = new Error();
    error.setId("0");
    error.setStatus("test");
    error.setCode("422");
    prepareJsonApiErrorResponse(List.of(error), 422);

    StepVerifier.create(instance.postMultipartForm("/test/upload", new LinkedMultiValueMap<>()))
        .verifyError(ApiException.class);
  }

  @Test
  public void badRequestAndUnprocessableWithoutBodyAreErrors() throws Exception {
    prepareErrorResponse(400);
    StepVerifier.create(instance.postMultipartForm("/test/upload", new LinkedMultiValueMap<>()))
        .verifyError(WebClientResponseException.class);

    prepareErrorResponse(422);
    StepVerifier.create(instance.postMultipartForm("/test/upload", new LinkedMultiValueMap<>()))
        .verifyError(WebClientResponseException.class);
  }

  @Test
  public void anUploadForAnotherUserIsNotSent(@TempDir Path folder) throws Exception {
    TokenRetriever tokenRetriever = Mockito.mock(TokenRetriever.class);
    Mockito.when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just(OAuthTokenFilterTest.tokenOf("8")));
    WebClient filtered = WebClient.builder()
        .baseUrl(String.format("http://localhost:%s", mockApi.getPort()))
        .filter(new OAuthTokenFilter(tokenRetriever))
        .build();
    FafApiAccessor accessor = new FafApiAccessor(clientProperties, () -> filtered);
    accessor.afterPropertiesSet();
    accessor.authorize();
    Path file = Files.write(folder.resolve("report.zip"), new byte[]{1});
    prepareVoidResponse();

    StepVerifier.create(accessor.uploadFileAs(7, "/test/upload", file, (written, total) -> {}, java.util.Map.of()))
        .verifyError(AccountMismatchException.class);

    assertEquals(0, mockApi.getRequestCount());
  }

  @Test
  public void test4xxError() throws Exception {
    prepareErrorResponse(403);

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection()))
        .verifyError();

    prepareErrorResponse(403);

    StepVerifier.create(instance.getAll(ElideNavigator.of(Game.class).collection()))
        .verifyError();
  }

  @Test
  public void test5xxError() throws Exception {
    prepareErrorResponse(500);

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection()))
        .verifyError();

    prepareErrorResponse(500);

    StepVerifier.create(instance.getAll(ElideNavigator.of(Game.class).collection()))
        .verifyError();
  }

  @Test
  public void test503ErrorRecovery() throws Exception {

    for (int i = 0; i < clientProperties.getApi().getRetryAttempts(); ++i) {
      prepareErrorResponse(503);
    }
    prepareJsonApiResponse(List.of());

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection()))
        .expectNextCount(1)
        .verifyComplete();

    for (int i = 0; i < clientProperties.getApi().getRetryAttempts(); ++i) {
      prepareErrorResponse(503);
    }
    prepareJsonApiResponse(List.of());

    StepVerifier.create(instance.getAll(ElideNavigator.of(Game.class).collection()))
        .verifyComplete();
  }

  @Test
  public void test503ErrorFailure() throws Exception {

    for (int i = 0; i < clientProperties.getApi().getRetryAttempts() + 1; ++i) {
      prepareErrorResponse(503);
    }

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection()))
        .verifyError();

    for (int i = 0; i < clientProperties.getApi().getRetryAttempts() + 1; ++i) {
      prepareErrorResponse(503);
    }

    StepVerifier.create(instance.getAll(ElideNavigator.of(Game.class).collection()))
        .verifyError();
  }

  @Test
  public void testUnknownError() throws Exception {
    prepareErrorResponse(599);

    StepVerifier.create(instance.getManyWithPageCount(ElideNavigator.of(Game.class).collection()))
        .verifyError();

    prepareErrorResponse(599);

    StepVerifier.create(instance.getAll(ElideNavigator.of(Game.class).collection()))
        .verifyError();
  }
}
