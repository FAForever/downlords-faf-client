package com.faforever.client.config;

import com.faforever.client.update.ClientConfiguration.OAuthEndpoint;
import com.faforever.client.update.ClientConfiguration.ServerEndpoints;
import com.faforever.client.update.ClientConfiguration.SocketEndpoint;
import com.faforever.client.update.ClientConfiguration.UrlEndpoint;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Data
@ConfigurationProperties(prefix = "faf-client", ignoreUnknownFields = false)
public class ClientProperties {

  private String mainWindowTitle = "FAF Client";
  private News news = new News();
  private ForgedAlliance forgedAlliance = new ForgedAlliance();
  private Irc irc = new Irc();
  private Server server = new Server();
  private Vault vault = new Vault();
  private Replay replay = new Replay();
  private Imgur imgur = new Imgur();
  private TrueSkill trueSkill = new TrueSkill();
  private Api api = new Api();
  private User user = new User();
  private Oauth oauth = new Oauth();
  private UnitDatabase unitDatabase = new UnitDatabase();
  private FAFDebugger fafDebugger = new FAFDebugger();
  private MapGenerator mapGenerator = new MapGenerator();
  private IceAdapter iceAdapter = new IceAdapter();
  private JuiceIceAdapter juiceIceAdapter = new JuiceIceAdapter();
  private Website website = new Website();
  private Discord discord = new Discord();
  private Statping statping = new Statping();
  private String translationProjectUrl;
  private String clientConfigUrl;
  /**
   * Addresses tried in order when the client config can't be read from {@link #clientConfigUrl}, for players whose
   * network doesn't reach the main one.
   */
  private List<String> clientConfigFallbackUrls = new ArrayList<>();
  private boolean useRemotePreferences;
  private Duration clientConfigConnectTimeout = Duration.ofSeconds(30);
  private Duration clientConfigReadTimeout = Duration.ofSeconds(30);
  private String userAgent;
  private Map<String, String> links = new HashMap<>();
  private Map<String, String> helpLinks = new HashMap<>();
  private List<String> vanillaGameHashes = new ArrayList<>();
  /** The addresses the client ships with, for the endpoints that don't name their own. */
  @Getter(AccessLevel.NONE)
  @Setter(AccessLevel.NONE)
  private ShippedAddresses shipped;

  @Data
  public static class News {
    /**
     * URL to fetch the RSS news feed from.
     */
    private String feedUrl;
  }

  @Data
  public static class ForgedAlliance {
    /**
     * Title of the Forged Alliance window. Required to find the window handle.
     */
    private String windowTitle = "Forged Alliance";

    /**
     * URL to download the ForgedAlliance.exe from.
     */
    private String exeUrl;
  }

  @Data
  public static class Irc {
    private String host;
    private int port;
    private boolean secure = true;
    /**
     * Channel to join by default.
     *
     * @deprecated shouldn't be known by the client but sent from the server.
     */
    @Deprecated
    private String defaultChannel = "#aeolus";
    private int reconnectDelay = (int) Duration.ofSeconds(5).toMillis();
  }

  @Data
  public static class Server {
    private String url;
    private int retryDelaySeconds = 5;
    private int retryAttempts = 60;
  }

  @Data
  public static class Vault {
    private String baseUrl;
    private String mapRulesUrl;
    private String modRulesUrl;
    private String mapValidationUrl;
    private String mapDownloadUrlFormat;
    private String mapPreviewUrlFormat;
    private String replayDownloadUrlFormat;
  }

  @Data
  public static class Replay {
    private int remotePort;
    private String replayFileFormat = "%d-%s.fafreplay";
    private String replayFileGlob = "*.fafreplay";
    // TODO this should acutally be reported by the server
    private int watchDelaySeconds = 300;
  }

  @Data
  public static class Imgur {
    private Upload upload = new Upload();

    @Data
    public static class Upload {
      private String baseUrl = "https://api.imgur.com/3/image";
      private String clientId;
      private int maxSize = 2097152;
    }
  }

  /**
   * @deprecated load from server
   */
  @Data
  @Deprecated
  public static class TrueSkill {
    private int initialStandardDeviation;
    private int initialMean;
    private int beta;
    private float dynamicFactor;
    private float drawProbability;
  }

  @Data
  public static class Website {
    private String baseUrl;
    private String reportUrl;
    private String newsHubUrl;
  }

  @Data
  public static class Api {
    private String baseUrl;
    private int retryBackoffSeconds = 5;
    private int retryAttempts = 5;
    private double retryJitter = .5;
    private int maxPageSize = 10000;
  }

  @Data
  public static class User {
    private String baseUrl;
  }

  private record ShippedAddresses(
      String contentBaseUrl,
      String mapDownloadUrlFormat,
      String mapPreviewUrlFormat,
      String exeUrl,
      String replayDownloadUrlFormat,
      String websiteBaseUrl,
      String reportUrl,
      String newsHubUrl,
      Map<String, String> links
  ) {}

  public void updateFromEndpoint(ServerEndpoints serverEndpoints) {
    if (shipped == null) {
      shipped = new ShippedAddresses(vault.getBaseUrl(), vault.getMapDownloadUrlFormat(),
                                     vault.getMapPreviewUrlFormat(), forgedAlliance.getExeUrl(),
                                     vault.getReplayDownloadUrlFormat(), website.getBaseUrl(), website.getReportUrl(),
                                     website.getNewsHubUrl(), new HashMap<>(links));
    }

    UrlEndpoint user = serverEndpoints.getUser();
    if (user != null) {
      this.user.setBaseUrl(user.getUrl());
    }

    SocketEndpoint chat = serverEndpoints.getChat();
    if (chat != null) {
      this.irc.setHost(chat.getHost());
      this.irc.setPort(chat.getPort());
      this.irc.setSecure(!serverEndpoints.getName().contains("Local server"));
    }

    UrlEndpoint api = serverEndpoints.getApi();
    if (api != null) {
      this.api.setBaseUrl(api.getUrl());
    }

    OAuthEndpoint oauth = serverEndpoints.getOauth();
    if (oauth != null) {
      this.oauth.setBaseUrl(oauth.getUrl());
    }

    // An endpoint without one of these three uses the shipped addresses, also after one that had it was selected.
    UrlEndpoint content = serverEndpoints.getContent();
    String contentBaseUrl = content != null ? withoutTrailingSlash(content.getUrl()) : shipped.contentBaseUrl();
    this.vault.setBaseUrl(contentBaseUrl);
    this.vault.setMapDownloadUrlFormat(
        rebase(shipped.mapDownloadUrlFormat(), shipped.contentBaseUrl(), contentBaseUrl));
    this.vault.setMapPreviewUrlFormat(rebase(shipped.mapPreviewUrlFormat(), shipped.contentBaseUrl(), contentBaseUrl));
    this.forgedAlliance.setExeUrl(rebase(shipped.exeUrl(), shipped.contentBaseUrl(), contentBaseUrl));

    UrlEndpoint replay = serverEndpoints.getReplay();
    this.vault.setReplayDownloadUrlFormat(
        replay != null ? withoutTrailingSlash(replay.getUrl()) + "/%s" : shipped.replayDownloadUrlFormat());

    UrlEndpoint website = serverEndpoints.getWebsite();
    String websiteBaseUrl = website != null ? withoutTrailingSlash(website.getUrl()) : shipped.websiteBaseUrl();
    this.website.setBaseUrl(websiteBaseUrl);
    this.website.setReportUrl(rebase(shipped.reportUrl(), shipped.websiteBaseUrl(), websiteBaseUrl));
    this.website.setNewsHubUrl(rebase(shipped.newsHubUrl(), shipped.websiteBaseUrl(), websiteBaseUrl));
    this.links.replaceAll((name, url) -> rebase(shipped.links().getOrDefault(name, url), shipped.websiteBaseUrl(),
                                                websiteBaseUrl));
  }

  /**
   * An address the lobby or the API named, on the content address of the selected endpoint. Those name the content
   * address the client was shipped with (a player's avatar, for one), whichever endpoint the player selected; any
   * other address is returned as it is.
   */
  public String onSelectedContent(String url) {
    return shipped == null ? url : rebase(url, shipped.contentBaseUrl(), vault.getBaseUrl());
  }

  /**
   * Moves an address that starts with {@code previousBaseUrl} to {@code baseUrl}; any other address is returned as it
   * is.
   */
  private static String rebase(String url, String previousBaseUrl, String baseUrl) {
    if (url == null || previousBaseUrl == null || previousBaseUrl.isEmpty() || !url.startsWith(previousBaseUrl)) {
      return url;
    }
    return baseUrl + url.substring(previousBaseUrl.length());
  }

  private static String withoutTrailingSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }

  @Data
  public static class UnitDatabase {
    private String spookiesUrl;
    private String etfreemanUrl;
  }

  @Data
  public static class IceAdapter {
    /** URL formats to download the ICE adapter from, tried in order until one succeeds. */
    private List<String> downloadUrlFormats = new ArrayList<>();
    private String repoAndOwnerName;
    private String queryLatestVersionUrl;
    /** Lists all releases including pre-releases, used when the user opted into ICE adapter pre-releases. */
    private String queryReleasesUrl;
  }

  @Data
  public static class JuiceIceAdapter {
    /** URL formats to download the Windows juice-ice-adapter binary from, tried in order until one succeeds. */
    private List<String> windowsDownloadUrlFormats = new ArrayList<>();
    /** URL formats to download the Linux juice-ice-adapter binary from, tried in order until one succeeds. */
    private List<String> linuxDownloadUrlFormats = new ArrayList<>();
    private String repoAndOwnerName;
    private String queryLatestVersionUrl;
    /** Lists all releases including pre-releases, used when the user opted into ICE adapter pre-releases. */
    private String queryReleasesUrl;
  }

  @Data
  public static class MapGenerator {
    private String downloadUrlFormat;
    private String repoAndOwnerName;
    private String queryLatestVersionUrl;
    private String queryVersionsUrl;
    private String queryReleaseUrlFormat;
    private int maxSupportedMajorVersion;
    private int minSupportedMajorVersion;
  }

  @Data
  public static class FAFDebugger {
    private String downloadUrlFormat;
    private String repoAndOwnerName;
    private String queryLatestVersionUrl;
  }

  @Data
  public static class Discord {
    private String applicationId;
    private String smallImageKey;
    private String bigImageKey;
    private String discordPrereleaseFeedbackChannelUrl;
    /** URL to join the FAF Discord server. */
    private String joinUrl;
  }

  @Data
  public static class Statping {
    private String apiRoot;
  }

  @Data
  public static class Oauth {
    private String baseUrl;
    private String clientId;
    private String scopes;
  }
}
