package com.faforever.client.config;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The way the client takes to FAF's services. Every region leads to the same services with the same accounts and games;
 * only the addresses differ, for players whose network doesn't reach the usual ones.
 */
@Getter
@RequiredArgsConstructor
public enum ServerRegion {
  DEFAULT("login.region.default", ""),
  /** Through FAF's relay in Russia: {@code api.ru.faforever.com} for {@code api.faforever.com}. */
  RUSSIA("login.region.russia", ".ru");

  /** The names that exist in every region. FAF's other names, its TURN servers among them, are used as they are. */
  private static final Set<String> SERVED = Set.of("hydra", "user", "api", "ice", "ws", "lobby", "content", "replay",
                                                   "replay-ws", "chat", "www", "downloads", "direct", "forum", "forums",
                                                   "wiki", "unitdb");

  /** A URL or a bare host of FAF's main or test server: scheme, service, region, domain. */
  private static final Pattern FAF_ADDRESS = Pattern.compile(
      "^((?:[a-z]+://)?)([a-z0-9-]+)(?:\\.ru)?(\\.faforever\\.(?:com|xyz))(?=[/:?#]|$)", Pattern.CASE_INSENSITIVE);

  private final String i18nKey;
  private final String label;

  /**
   * The address of this region for {@code address}, a URL or a host that may name any region. An address that isn't one
   * of FAF's services is returned as it is.
   */
  public String localize(String address) {
    if (address == null) {
      return null;
    }
    Matcher matcher = FAF_ADDRESS.matcher(address);
    if (!matcher.find() || !SERVED.contains(matcher.group(2).toLowerCase(Locale.ROOT))) {
      return address;
    }
    return matcher.group(1) + matcher.group(2) + label + matcher.group(3) + address.substring(matcher.end());
  }
}
