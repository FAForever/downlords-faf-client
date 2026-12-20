package com.faforever.client.api;

import com.faforever.client.test.ServiceTest;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class OAuthTokenFilterTest extends ServiceTest {

  @Mock
  private TokenRetriever tokenRetriever;
  @Mock
  private ExchangeFunction next;

  private OAuthTokenFilter instance;

  static String tokenOf(String subject) {
    return new PlainJWT(new JWTClaimsSet.Builder().subject(subject).build()).serialize();
  }

  @BeforeEach
  public void setUp() {
    instance = new OAuthTokenFilter(tokenRetriever);
  }

  private ClientRequest request(Integer requiredUserId) {
    ClientRequest.Builder builder = ClientRequest.create(HttpMethod.POST, URI.create("http://localhost/upload"));
    if (requiredUserId != null) {
      builder.attribute(OAuthTokenFilter.REQUIRED_USER_ID, requiredUserId);
    }
    return builder.build();
  }

  @Test
  public void aRequestWithoutUserIsSentWithTheToken() {
    String token = tokenOf("8");
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just(token));
    when(next.exchange(any())).thenReturn(Mono.just(mock(ClientResponse.class)));

    StepVerifier.create(instance.filter(request(null), next)).expectNextCount(1).verifyComplete();

    ArgumentCaptor<ClientRequest> sent = ArgumentCaptor.forClass(ClientRequest.class);
    verify(next).exchange(sent.capture());
    assertEquals("Bearer " + token, sent.getValue().headers().getFirst(HttpHeaders.AUTHORIZATION));
  }

  @Test
  public void aRequestForTheSignedInUserIsSent() {
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just(tokenOf("7")));
    when(next.exchange(any())).thenReturn(Mono.just(mock(ClientResponse.class)));

    StepVerifier.create(instance.filter(request(7), next)).expectNextCount(1).verifyComplete();
  }

  @Test
  public void aRequestForAnotherUserIsNotSent() {
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just(tokenOf("8")));

    StepVerifier.create(instance.filter(request(7), next)).verifyError(AccountMismatchException.class);

    verify(next, never()).exchange(any());
  }

  @Test
  public void aRequestForAUserIsNotSentWithATokenWhoseUserIsUnknown() {
    when(tokenRetriever.getRefreshedTokenValue()).thenReturn(Mono.just("not a token"));

    StepVerifier.create(instance.filter(request(7), next)).verifyError(AccountMismatchException.class);

    verify(next, never()).exchange(any());
  }
}
