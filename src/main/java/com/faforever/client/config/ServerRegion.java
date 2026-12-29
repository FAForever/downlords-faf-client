package com.faforever.client.config;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A way the client takes to FAF's services. Every region leads to the same services with the same accounts and games;
 * only the addresses differ, for players whose network doesn't reach the usual ones: {@code api.ru.faforever.com} is
 * {@code api.faforever.com} in the region {@code ru}.
 *
 * @param id the region's part of the addresses, empty for the usual ones
 * @param name shown to the player when the client has no translation for the region, the id if there is none
 */
public record ServerRegion(String id, String name) {

  /** The usual addresses. */
  public static final ServerRegion DIRECT = new ServerRegion("", "FAF");

  /**
   * The names that exist in every region. FAF's other names are used as they are, its TURN servers among them, and the
   * unit database, which GitHub serves.
   */
  private static final Set<String> SERVED = Set.of("hydra", "user", "api", "ws", "content", "replay", "replay-ws",
                                                   "chat", "www", "downloads", "direct", "forum", "forums", "wiki");

  /**
   * A URL or a bare host of one of FAF's servers: scheme, service, region, domain. The last part of the domain differs
   * between the main, the test and a developer's local server.
   */
  private static final Pattern FAF_ADDRESS = Pattern.compile(
      "^((?:[a-z]+://)?)([a-z0-9-]+)(?:\\.([a-z0-9-]+))?(\\.faforever\\.[a-z0-9-]+)(?=[/:?#]|$)",
      Pattern.CASE_INSENSITIVE);

  private static final Pattern ID = Pattern.compile("[a-z0-9-]+");

  public ServerRegion {
    name = name == null ? id : name;
  }

  static boolean isValidId(String id) {
    return id != null && ID.matcher(id).matches();
  }

  /**
   * The address of this region for {@code address}, a URL or a host that may name any of the {@code knownIds}. An
   * address that isn't one of FAF's services is returned as it is.
   */
  String localize(String address, Collection<String> knownIds) {
    if (address == null) {
      return null;
    }
    Matcher matcher = FAF_ADDRESS.matcher(address);
    if (!matcher.find() || !SERVED.contains(matcher.group(2).toLowerCase(Locale.ROOT))) {
      return address;
    }
    String currentId = matcher.group(3);
    if (currentId != null && !knownIds.contains(currentId.toLowerCase(Locale.ROOT))) {
      return address;
    }
    String label = id.isEmpty() ? "" : "." + id;
    return matcher.group(1) + matcher.group(2) + label + matcher.group(4) + address.substring(matcher.end());
  }
}
