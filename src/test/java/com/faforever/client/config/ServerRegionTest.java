package com.faforever.client.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ServerRegionTest {

  private static final ServerRegion RUSSIA = new ServerRegion("ru", "Russia");
  private static final List<String> KNOWN_IDS = List.of("ru", "kz");

  @ParameterizedTest
  @CsvSource({
      "https://api.faforever.com, https://api.ru.faforever.com",
      "wss://ws.faforever.com/?verify=1-a%2Bb, wss://ws.ru.faforever.com/?verify=1-a%2Bb",
      "wss://replay-ws.faforever.xyz, wss://replay-ws.ru.faforever.xyz",
      "https://content.faforever.com:443/faf/a.png, https://content.ru.faforever.com:443/faf/a.png",
      "chat.faforever.com, chat.ru.faforever.com",
      "http://api.faforever.localhost, http://api.ru.faforever.localhost",
      "http://api.faforever.dev:8010/a, http://api.ru.faforever.dev:8010/a",
  })
  public void testFafAddressesMoveBothWays(String usual, String russia) {
    assertEquals(russia, RUSSIA.localize(usual, KNOWN_IDS));
    assertEquals(russia, RUSSIA.localize(russia, KNOWN_IDS));
    assertEquals(usual, ServerRegion.DIRECT.localize(russia, KNOWN_IDS));
    assertEquals(usual, ServerRegion.DIRECT.localize(usual, KNOWN_IDS));
  }

  @Test
  public void testAnAddressMovesFromOneRegionToAnother() {
    assertEquals("https://api.ru.faforever.com", RUSSIA.localize("https://api.kz.faforever.com", KNOWN_IDS));
  }

  @Test
  public void testARegionWithoutANameShowsItsId() {
    assertEquals("kz", new ServerRegion("kz", null).name());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "https://github.com/FAForever/faf-java-commons",
      "https://turn.faforever.com",
      "https://unitdb.faforever.com/",
      "https://api.faforever.com.example.org/a",
      "https://api.staging.faforever.com",
      "https://example.org/?from=https://api.faforever.com",
      "http://localhost:8010",
      "file:/C:/mods/a.zip",
      "",
  })
  public void testOtherAddressesStay(String address) {
    assertEquals(address, RUSSIA.localize(address, KNOWN_IDS));
    assertEquals(address, ServerRegion.DIRECT.localize(address, KNOWN_IDS));
  }
}
