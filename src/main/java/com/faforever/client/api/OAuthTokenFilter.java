package com.faforever.client.api;

import com.nimbusds.jwt.JWTParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
@Slf4j
public class OAuthTokenFilter implements ExchangeFilterFunction {

  /**
   * Request attribute: the id of the only user whose token the request may be sent with. The API takes the user from the
   * token's subject.
   */
  public static final String REQUIRED_USER_ID = OAuthTokenFilter.class.getName() + ".requiredUserId";

  private final TokenRetriever tokenRetriever;

  @Override
  public @NotNull Mono<ClientResponse> filter(@NotNull ClientRequest request, @NotNull ExchangeFunction next) {
    return tokenRetriever.getRefreshedTokenValue().flatMap(token -> {
      Object requiredUserId = request.attribute(REQUIRED_USER_ID).orElse(null);
      if (requiredUserId != null && !requiredUserId.toString().equals(subjectOf(token))) {
        return Mono.error(new AccountMismatchException(
            "Request to " + request.url() + " is for user " + requiredUserId + ", another account is signed in"));
      }
      return next.exchange(ClientRequest.from(request)
          .headers(headers -> headers.add(HttpHeaders.AUTHORIZATION, "Bearer " + token))
          .build());
    });
  }

  private static String subjectOf(String token) {
    try {
      return JWTParser.parse(token).getJWTClaimsSet().getSubject();
    } catch (Exception e) {
      log.warn("Could not read the subject of the access token", e);
      return null;
    }
  }
}
