package com.faforever.client.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CompletableFuture;

@Component
@Slf4j
public class FileSizeReader {

  private static final int TIMEOUT_MILLIS = 10_000;

  /** The size of the file, or -1 when it can't be read. */
  public CompletableFuture<Integer> getFileSize(URL url) {
    return CompletableFuture.supplyAsync(() -> {
      HttpURLConnection connection = null;
      try {
        connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod(HttpMethod.GET.name());
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
          log.warn("Could not read the size of `{}`, status {}", url, connection.getResponseCode());
          return -1;
        }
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
