package com.faforever.client.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ServerRegionTest {

  @ParameterizedTest
  @CsvSource({
      "https://api.faforever.com, https://api.ru.faforever.com",
      "wss://ws.faforever.com/?verify=1-a%2Bb, wss://ws.ru.faforever.com/?verify=1-a%2Bb",
      "wss://replay-ws.faforever.xyz, wss://replay-ws.ru.faforever.xyz",
      "https://content.faforever.com:443/faf/a.png, https://content.ru.faforever.com:443/faf/a.png",
      "chat.faforever.com, chat.ru.faforever.com",
  })
  public void testFafAddressesMoveBothWays(String usual, String russia) {
    assertEquals(russia, ServerRegion.RUSSIA.localize(usual));
    assertEquals(russia, ServerRegion.RUSSIA.localize(russia));
    assertEquals(usual, ServerRegion.DEFAULT.localize(russia));
    assertEquals(usual, ServerRegion.DEFAULT.localize(usual));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "https://github.com/FAForever/faf-java-commons",
      "https://turn.faforever.com",
      "https://unitdb.faforever.com/",
      "https://api.faforever.com.example.org/a",
      "https://example.org/?from=https://api.faforever.com",
      "http://localhost:8010",
      "file:/C:/mods/a.zip",
      "",
  })
  public void testOtherAddressesStay(String address) {
    assertEquals(address, ServerRegion.RUSSIA.localize(address));
    assertEquals(address, ServerRegion.DEFAULT.localize(address));
  }
}
