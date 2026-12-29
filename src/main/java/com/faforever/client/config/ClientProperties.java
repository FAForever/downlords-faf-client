package com.faforever.client.config;

import com.faforever.client.update.ClientConfiguration.OAuthEndpoint;
import com.faforever.client.update.ClientConfiguration.ServerEndpoints;
import com.faforever.client.update.ClientConfiguration.SocketEndpoint;
import com.faforever.client.update.ClientConfiguration.UrlEndpoint;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.web.util.UriUtils;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Data
@ConfigurationProperties(prefix = "faf-client", ignoreUnknownFields = false)
public class ClientProperties {

  private static final Pattern NOT_IN_A_PATH = Pattern.compile(
      "[^\\w\\-.~:/?#@!$&'()*+,;=%]|%(?!\\p{XDigit}{2})");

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
  private boolean useRemotePreferences;
  private Duration clientConfigConnectTimeout = Duration.ofSeconds(30);
  private Duration clientConfigReadTimeout = Duration.ofSeconds(30);
  private String userAgent;
  private Map<String, String> links = new HashMap<>();
  private Map<String, String> helpLinks = new HashMap<>();
  private List<String> vanillaGameHashes = new ArrayList<>();
  /** The ways to FAF beside the usual addresses. The client config can add more, see {@link #addRegions}. */
  private volatile List<ServerRegion> regions = new ArrayList<>();
  @Setter(AccessLevel.NONE)
  private volatile ServerRegion region = ServerRegion.DIRECT;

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

  public synchronized void updateFromEndpoint(ServerEndpoints serverEndpoints) {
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

    applyRegion();
  }

  /**
   * Takes that way to FAF's services from now on: moves every address to it. A region that isn't known yet, because the
   * client config that names it wasn't read, is taken as well.
   */
  public synchronized void selectRegion(String id) {
    if (ServerRegion.isValidId(id) && regions.stream().noneMatch(known -> known.id().equals(id))) {
      addRegions(List.of(new ServerRegion(id, id)));
    }
    region = findRegion(id);
    applyRegion();
  }

  /** Adds the regions the client config names, so that a new one doesn't need a new client. */
  public synchronized void addRegions(Collection<ServerRegion> newRegions) {
    Map<String, ServerRegion> regionsById = new LinkedHashMap<>();
    regions.forEach(known -> regionsById.put(known.id(), known));
    newRegions.stream()
              .filter(newRegion -> ServerRegion.isValidId(newRegion.id()))
              .forEach(newRegion -> regionsById.put(newRegion.id(), newRegion));
    regions = List.copyOf(regionsById.values());
    region = findRegion(region.id());
  }

  private ServerRegion findRegion(String id) {
    return regions.stream().filter(known -> known.id().equals(id)).findFirst().orElse(ServerRegion.DIRECT);
  }

  /**
   * The address as the selected region reaches it. The API and the user service hand out the region's addresses
   * themselves; this is for the others: our own ones, the client config, and what the lobby and the database name.
   */
  public String inRegion(String address) {
    return inRegion(address, region);
  }

  private String inRegion(String address, ServerRegion region) {
    return region.localize(address, regions.stream().map(ServerRegion::id).collect(Collectors.toSet()));
  }

  /**
   * The address in every region, for what is read while it isn't known which of them the player's network reaches: the
   * selected region first, then the usual address, then the others.
   */
  public Set<String> inEveryRegion(String address) {
    return Stream.concat(Stream.of(region, ServerRegion.DIRECT), regions.stream())
                 .map(everyRegion -> inRegion(address, everyRegion))
                 .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /** {@link #inRegion(String)} for a URL. */
  public URL inRegion(URL url) {
    if (url == null) {
      return null;
    }
    try {
      return URI.create(encodePath(inRegion(url.toExternalForm()))).toURL();
    } catch (IllegalArgumentException | MalformedURLException e) {
      return url;
    }
  }

  /** Encodes what a URI doesn't take, such as the spaces in the database's file names, and keeps what is encoded. */
  private static String encodePath(String address) {
    int path = address.indexOf('/', address.indexOf("://") + 3);
    if (path < 0) {
      return address;
    }
    return address.substring(0, path) + NOT_IN_A_PATH.matcher(address.substring(path)).replaceAll(
        character -> UriUtils.encode(character.group(), StandardCharsets.UTF_8));
  }

  private List<String> inRegion(List<String> addresses) {
    return addresses.stream().map(address -> inRegion(address)).toList();
  }

  private void applyRegion() {
    user.setBaseUrl(inRegion(user.getBaseUrl()));
    api.setBaseUrl(inRegion(api.getBaseUrl()));
    oauth.setBaseUrl(inRegion(oauth.getBaseUrl()));
    irc.setHost(inRegion(irc.getHost()));
    vault.setBaseUrl(inRegion(vault.getBaseUrl()));
    vault.setMapRulesUrl(inRegion(vault.getMapRulesUrl()));
    vault.setModRulesUrl(inRegion(vault.getModRulesUrl()));
    vault.setMapValidationUrl(inRegion(vault.getMapValidationUrl()));
    vault.setMapDownloadUrlFormat(inRegion(vault.getMapDownloadUrlFormat()));
    vault.setMapPreviewUrlFormat(inRegion(vault.getMapPreviewUrlFormat()));
    vault.setReplayDownloadUrlFormat(inRegion(vault.getReplayDownloadUrlFormat()));
    forgedAlliance.setExeUrl(inRegion(forgedAlliance.getExeUrl()));
    website.setBaseUrl(inRegion(website.getBaseUrl()));
    website.setReportUrl(inRegion(website.getReportUrl()));
    website.setNewsHubUrl(inRegion(website.getNewsHubUrl()));
    iceAdapter.setDownloadUrlFormats(inRegion(iceAdapter.getDownloadUrlFormats()));
    juiceIceAdapter.setWindowsDownloadUrlFormats(inRegion(juiceIceAdapter.getWindowsDownloadUrlFormats()));
    juiceIceAdapter.setLinuxDownloadUrlFormats(inRegion(juiceIceAdapter.getLinuxDownloadUrlFormats()));
    links.replaceAll((name, url) -> inRegion(url));
    helpLinks.replaceAll((name, url) -> inRegion(url));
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
