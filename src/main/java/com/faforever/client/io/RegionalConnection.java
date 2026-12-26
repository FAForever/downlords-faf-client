package com.faforever.client.io;

import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import lombok.experimental.UtilityClass;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.net.URLConnection;
import java.util.function.Consumer;

/**
 * Opens downloads at the address the player's region gives them. FAF's services redirect every player to the usual
 * addresses, so in another region the redirects are followed here, each one at that region's address.
 */
@UtilityClass
public class RegionalConnection {

  private static final int MAX_REDIRECTS = 20; // what HttpURLConnection allows

  public URLConnection open(URL url, ClientProperties clientProperties) throws IOException {
    return open(url, clientProperties, connection -> {});
  }

  /**
   * @param setup sets the headers and limits of a connection before it is used; called for every redirect, too
   */
  public URLConnection open(URL url, ClientProperties clientProperties,
                            Consumer<URLConnection> setup) throws IOException {
    URL address = clientProperties.inRegion(url);
    for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
      URLConnection connection = address.openConnection();
      setup.accept(connection);
      if (clientProperties.getRegion() == ServerRegion.DEFAULT || !(connection instanceof HttpURLConnection http)) {
        return connection;
      }

      http.setInstanceFollowRedirects(false);
      String location = isRedirect(http.getResponseCode()) ? http.getHeaderField("Location") : null;
      if (location == null) {
        return connection;
      }
      URL next = clientProperties.inRegion(new URL(address, location));
      if (!next.getProtocol().equals(address.getProtocol())) {
        throw new ProtocolException("Refusing the redirect from `%s` to `%s`".formatted(address, next));
      }
      http.disconnect();
      address = next;
    }
    throw new ProtocolException("Too many redirects from `%s`".formatted(url));
  }

  private boolean isRedirect(int status) {
    return switch (status) {
      case HttpURLConnection.HTTP_MOVED_PERM, HttpURLConnection.HTTP_MOVED_TEMP, HttpURLConnection.HTTP_SEE_OTHER,
           307, 308 -> true;
      default -> false;
    };
  }
}
