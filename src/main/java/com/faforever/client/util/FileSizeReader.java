package com.faforever.client.util;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.io.RegionalConnection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CompletableFuture;

@Component
@Slf4j
@RequiredArgsConstructor
public class FileSizeReader {

  private final ClientProperties clientProperties;

  public CompletableFuture<Integer> getFileSize(URL url) {
    return CompletableFuture.supplyAsync(() -> {
      HttpURLConnection connection = null;
      try {
        connection = (HttpURLConnection) RegionalConnection.open(url, clientProperties);
        return connection.getContentLength();
      } catch (IOException e) {
        log.error("Could not open connection to file download", e);
        return -1;
      } finally {
        if (connection != null) {
          connection.disconnect();
        }
      }
    });
  }
}
