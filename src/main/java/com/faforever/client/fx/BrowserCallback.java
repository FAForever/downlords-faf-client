package com.faforever.client.fx;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.main.event.ShowReplayEvent;
import com.faforever.client.navigation.NavigationHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("WeakerAccess")
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
@RequiredArgsConstructor
public class BrowserCallback {

  private final PlatformService platformService;
  private final ClientProperties clientProperties;
  private final NavigationHandler navigationHandler;

  /** Made for each click: the format changes with the environment and the region the player selects. */
  private Pattern replayUrlPattern() {
    String urlFormat = clientProperties.inRegion(clientProperties.getVault().getReplayDownloadUrlFormat());
    String[] splitFormat = urlFormat.split("%s");
    return Pattern.compile(Pattern.quote(splitFormat[0]) + "(\\d+)" + Pattern.compile(splitFormat.length == 2 ? splitFormat[1] : ""));
  }

  /**
   * Called from JavaScript when user clicked a URL.
   */
  @SuppressWarnings("unused")
  public void openUrl(String url) {
    Matcher replayUrlMatcher = replayUrlPattern().matcher(clientProperties.inRegion(url));
    if (!replayUrlMatcher.matches()) {
      platformService.showDocument(url);
      return;
    }

    String replayId = replayUrlMatcher.group(1);
    navigationHandler.navigateTo(new ShowReplayEvent(Integer.parseInt(replayId)));
  }
}
