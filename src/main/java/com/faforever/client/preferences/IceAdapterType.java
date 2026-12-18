package com.faforever.client.preferences;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum IceAdapterType {
  @JsonEnumDefaultValue
  JAVA("settings.fa.iceAdapterType.java"),
  JUICE("settings.fa.iceAdapterType.juice"),
  /**
   * No adapter: the game runs its own peer links and the client serves GPGNet. Only the rebuilt engine can; with any
   * other exe the client starts the Java adapter.
   */
  BUILT_IN("settings.fa.iceAdapterType.builtIn");

  private final String i18nKey;
}
