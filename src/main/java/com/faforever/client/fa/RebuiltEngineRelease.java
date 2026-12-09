package com.faforever.client.fa;

import com.faforever.client.exception.MajorNotifiableException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;

/**
 * Checks that a rebuilt engine exe is one of its official releases, as the engine itself does before it lets a launcher
 * run its lobby: {@code release.json} and {@code release.json.sig} next to the exe, the signature made with the
 * project's release key over the file's bytes, and a game file listed there with the SHA-256 the exe has. The
 * engine's installer and updater put both files there. Checking first means a copy that would refuse the launch is
 * reported here, before the client asks the server for a game.
 */
@Slf4j
@Component
public class RebuiltEngineRelease {

  /** The public half of the rebuilt engine's release key (Ed25519, X.509 SubjectPublicKeyInfo). */
  static final String RELEASE_KEY = "MCowBQYDK2VwAyEAGwe23YDw6gg2fdWV9hpkObaSwucIabVR6IMwkGdEPzw=";

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  private final PublicKey releaseKey;

  public RebuiltEngineRelease() {
    this(decodeKey(RELEASE_KEY));
  }

  RebuiltEngineRelease(PublicKey releaseKey) {
    this.releaseKey = releaseKey;
  }

  static PublicKey decodeKey(String base64) {
    try {
      return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("The release key can't be read", e);
    }
  }

  /** Thrown when the exe isn't an official release: the game would refuse to be started by the client. */
  public static class NotOfficialException extends MajorNotifiableException {
    public NotOfficialException(Path executable, String reason) {
      super("%s is not an official release of the rebuilt engine: %s".formatted(executable, reason), null,
            "game.rebuiltEngine.notOfficial", reason);
    }
  }

  /** The last check's answer, kept while the exe is the same file (path, size, time). */
  private record Checked(Path path, long size, long modified, String tag, NotOfficialException refusal) {}

  private volatile Checked lastChecked;

  /** Whether {@code executable} passes {@link #check}, without the exception. */
  public boolean isOfficial(Path executable) {
    try {
      check(executable);
      return true;
    } catch (NotOfficialException e) {
      return false;
    }
  }

  /**
   * Returns the release's tag when {@code executable} is an official release that takes a game the client starts, else
   * throws {@link NotOfficialException}. The answer is kept while the file stays the same.
   */
  public String check(Path executable) {
    Path path = executable.toAbsolutePath();
    long size;
    long modified;
    try {
      size = Files.size(path);
      modified = Files.getLastModifiedTime(path).toMillis();
    } catch (IOException e) {
      throw new NotOfficialException(executable, "the exe can't be read");
    }
    Checked last = lastChecked;
    if (last == null || !last.path().equals(path) || last.size() != size || last.modified() != modified) {
      String tag = null;
      NotOfficialException refusal = null;
      try {
        tag = checkNow(path);
      } catch (NotOfficialException e) {
        refusal = e;
      }
      last = new Checked(path, size, modified, tag, refusal);
      lastChecked = last;
    }
    if (last.refusal() != null) {
      throw last.refusal();
    }
    return last.tag();
  }

  private String checkNow(Path executable) {
    if (!RebuiltEngineExecutable.takesOutsideLaunch(executable)) {
      throw new NotOfficialException(executable, "this version of it can't be started by the client; update it");
    }
    Path folder = executable.getParent();
    byte[] manifest;
    byte[] signature;
    try {
      manifest = Files.readAllBytes(folder.resolve("release.json"));
      signature = Files.readAllBytes(folder.resolve("release.json.sig"));
    } catch (IOException e) {
      throw new NotOfficialException(executable, "there is no signed release.json next to it");
    }
    if (!verify(manifest, signature)) {
      throw new NotOfficialException(executable, "its release.json isn't signed by the engine's release key");
    }

    JsonNode root;
    try {
      root = OBJECT_MAPPER.readTree(manifest);
    } catch (IOException e) {
      throw new NotOfficialException(executable, "its release.json can't be read");
    }
    String tag = root.path("tag").asText("");
    if (root.path("schema").asInt(0) != 1 || tag.isEmpty()) {
      throw new NotOfficialException(executable, "its release.json can't be read");
    }
    // By content, not by name: the exe may be ForgedAlliance.exe here and main_x64.exe in the release.
    String sha256 = sha256(executable);
    Iterator<Map.Entry<String, JsonNode>> files = root.path("files").fields();
    while (!sha256.isEmpty() && files.hasNext()) {
      JsonNode file = files.next().getValue();
      if (!file.has("package") && !file.has("setup") && file.path("sha256").asText("").equalsIgnoreCase(sha256)) {
        log.info("`{}` is the rebuilt engine's release {}", executable, tag);
        return tag;
      }
    }
    throw new NotOfficialException(executable, "the exe isn't a file of release %s beside it".formatted(tag));
  }

  private boolean verify(byte[] data, byte[] signature) {
    try {
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(releaseKey);
      verifier.update(data);
      return verifier.verify(signature);
    } catch (GeneralSecurityException e) {
      log.debug("The release signature could not be checked", e);
      return false;
    }
  }

  private static String sha256(Path file) {
    try (InputStream in = Files.newInputStream(file)) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[1 << 16];
      for (int read; (read = in.read(buffer)) > 0; ) {
        digest.update(buffer, 0, read);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (IOException | GeneralSecurityException e) {
      return "";
    }
  }
}
