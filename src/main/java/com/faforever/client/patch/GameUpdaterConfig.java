package com.faforever.client.patch;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

@Configuration
public class GameUpdaterConfig {

  /**
   * In the {@code local} profile the game is never updated. The implementation is chosen at runtime rather than through
   * {@code @Profile} bean conditions, because Spring AOT fixes bean conditions at build time.
   */
  @Bean
  @Primary
  public GameUpdater gameUpdater(Environment environment, ObjectProvider<GameUpdaterImpl> gameUpdaterImpl,
                                 ObjectProvider<NoOpGameUpdater> noOpGameUpdater) {
    return environment.matchesProfiles("local") ? noOpGameUpdater.getObject() : gameUpdaterImpl.getObject();
  }
}
