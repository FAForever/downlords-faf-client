package com.faforever.client.config;

import com.faforever.client.api.HmacTokenFilter;
import com.faforever.client.api.OAuthTokenFilter;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Scope;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;

@Configuration
public class WebClientConfig {

  /**
   * Spring Boot beans that are only used to build {@link WebClient}s. Building them (Reactor Netty, Jackson codecs) is
   * slow and nothing needs a WebClient during startup, so they are created on first use instead.
   */
  private static final List<String> LAZY_WEB_CLIENT_BEANS = List.of("clientHttpConnector",
                                                                    "webClientHttpConnectorCustomizer",
                                                                    "exchangeStrategiesCustomizer",
                                                                    "jacksonCodecCustomizer");

  @Bean
  static BeanFactoryPostProcessor lazyWebClientBeansPostProcessor() {
    return beanFactory -> LAZY_WEB_CLIENT_BEANS.stream()
                                               .filter(beanFactory::containsBeanDefinition)
                                               .forEach(beanName -> beanFactory.getBeanDefinition(beanName)
                                                                               .setLazyInit(true));
  }

  @Bean
  @Lazy
  public WebClient defaultWebClient(WebClient.Builder webClientBuilder) {
    return webClientBuilder.build();
  }

  @Bean
  @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
  public WebClient apiWebClient(WebClient.Builder webClientBuilder, OAuthTokenFilter oAuthTokenFilter,
                                HmacTokenFilter hmacTokenFilter, ClientProperties clientProperties) {
    return webClientBuilder.baseUrl(clientProperties.getApi().getBaseUrl())
                           .filter(oAuthTokenFilter)
                           .filter(hmacTokenFilter)
                           .build();
  }

  @Bean
  @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
  public WebClient userWebClient(WebClient.Builder webClientBuilder, OAuthTokenFilter oAuthTokenFilter,
                                 HmacTokenFilter hmacTokenFilter, ClientProperties clientProperties) {
    return webClientBuilder.baseUrl(clientProperties.getUser().getBaseUrl())
                           .filter(oAuthTokenFilter)
                           .filter(hmacTokenFilter)
                           .build();
  }

}
