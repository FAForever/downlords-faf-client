package com.faforever.client.preferences;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum IceAdapterType {
  @JsonEnumDefaultValue
  JAVA("settings.fa.iceAdapterType.java"),
  JUICE("settings.fa.iceAdapterType.juice");

  private final String i18nKey;
}
