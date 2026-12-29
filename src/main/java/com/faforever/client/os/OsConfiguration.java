package com.faforever.client.os;

import com.faforever.client.FafClientApplication;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.SystemUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
@Slf4j
public class OsConfiguration {

  /**
   * Chooses the operating system at runtime rather than through {@code @Profile} bean conditions, because Spring AOT
   * fixes bean conditions at build time, and the client is built for every OS on a single machine. An OS profile, if
   * active, still overrides the detected operating system.
   */
  @Bean
  public OperatingSystem operatingSystem(Environment environment) {
    if (environment.matchesProfiles(FafClientApplication.PROFILE_WINDOWS)) {
      return new OsWindows();
    } else if (environment.matchesProfiles(FafClientApplication.PROFILE_LINUX)) {
      return new OsPosix();
    } else if (environment.matchesProfiles(FafClientApplication.PROFILE_MAC)) {
      return new OsMac();
    }

    if (SystemUtils.IS_OS_WINDOWS) {
      return new OsWindows();
    } else if (SystemUtils.IS_OS_LINUX) {
      return new OsPosix();
    } else if (SystemUtils.IS_OS_MAC_OSX) {
      return new OsMac();
    } else {
      log.warn("Detected unsupported operating system. Feature may not work. Use on your own risk.");
      return new OsUnknown();
    }
  }
}
