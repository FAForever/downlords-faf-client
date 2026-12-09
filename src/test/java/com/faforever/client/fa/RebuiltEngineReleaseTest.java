package com.faforever.client.fa;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class RebuiltEngineReleaseTest {

  @TempDir
  public Path folder;

  private PrivateKey releaseKey;
  private RebuiltEngineRelease instance;
  private Path exe;

  @BeforeEach
  public void setUp() throws Exception {
    KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    releaseKey = pair.getPrivate();
    instance = new RebuiltEngineRelease(pair.getPublic());
    // The client runs the exe as ForgedAlliance.exe; the release names it main_x64.exe.
    exe = Files.writeString(folder.resolve("ForgedAlliance.exe"), "the engine");
  }

  private static String sha256(String text) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  private void writeRelease(String json, PrivateKey key) throws Exception {
    byte[] data = json.getBytes(StandardCharsets.UTF_8);
    Signature signer = Signature.getInstance("Ed25519");
    signer.initSign(key);
    signer.update(data);
    Files.write(folder.resolve("release.json"), data);
    Files.write(folder.resolve("release.json.sig"), signer.sign());
  }

  private String release(String exeSha256) throws Exception {
    return """
        {"schema": 1, "tag": "2026.12.003", "files": {
          "main_x64.exe": {"sha256": "%s"},
          "scfa-engine-2026.12.003-x64.zip": {"package": "windows-x64", "sha256": "%s"},
          "scfa-re-setup.exe": {"setup": "windows", "sha256": "%s"}}}
        """.formatted(exeSha256, sha256("package"), sha256("setup"));
  }

  @Test
  public void testAnOfficialReleaseUnderAnotherName() throws Exception {
    writeRelease(release(sha256("the engine").toUpperCase()), releaseKey);

    assertEquals("2026.12.003", instance.check(exe));
  }

  @Test
  public void testNoReleaseJson() {
    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAnotherKeysSignature() throws Exception {
    writeRelease(release(sha256("the engine")), KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate());

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAChangedReleaseJson() throws Exception {
    writeRelease(release(sha256("the engine")), releaseKey);
    Files.writeString(folder.resolve("release.json"), release(sha256("the engine")).replace("2026.12.003", "2026.12.004"));

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAnExeTheReleaseDoesNotHave() throws Exception {
    writeRelease(release(sha256("another build")), releaseKey);

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAPackageOrSetupIsNotTheGame() throws Exception {
    writeRelease(release(sha256("another build")), releaseKey);
    Files.writeString(exe, "package");
    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
    Files.writeString(exe, "setup");
    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testTheReleaseKeyReads() {
    assertNotNull(RebuiltEngineRelease.decodeKey(RebuiltEngineRelease.RELEASE_KEY));
    assertNotNull(new RebuiltEngineRelease());
  }
}
