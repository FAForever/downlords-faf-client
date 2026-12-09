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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    // The client may run the exe as ForgedAlliance.exe; the release names it main.exe.
    exe = TestExecutables.writeRebuiltEngine(folder.resolve("ForgedAlliance.exe"), "2026.12.003",
                                             RebuiltEngineExecutable.OUTSIDE_LAUNCH);
  }

  private static String sha256(String text) throws Exception {
    return sha256(text.getBytes(StandardCharsets.UTF_8));
  }

  private static String sha256(byte[] data) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
  }

  private String exeSha256() throws Exception {
    return sha256(Files.readAllBytes(exe));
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
          "main.exe": {"sha256": "%s"},
          "scfa-engine-2026.12.003-x64.zip": {"package": "windows-x64", "sha256": "%s"},
          "scfa-re-setup.exe": {"setup": "windows", "sha256": "%s"}}}
        """.formatted(exeSha256, sha256("package"), sha256("setup"));
  }

  @Test
  public void testAnOfficialReleaseUnderAnotherName() throws Exception {
    writeRelease(release(exeSha256().toUpperCase()), releaseKey);

    assertEquals("2026.12.003", instance.check(exe));
    assertTrue(instance.isOfficial(exe));
  }

  @Test
  public void testAReleaseFromBeforeTheCheckIsRefused() throws Exception {
    // Signed and listed, but such a build takes the lobby link on any network or ignores it.
    exe = TestExecutables.writeRebuiltEngine(folder.resolve("ForgedAlliance.exe"), "2026.12.001", null);
    writeRelease(release(exeSha256()), releaseKey);

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
    assertFalse(instance.isOfficial(exe));
  }

  @Test
  public void testAChangedExeIsCheckedAgain() throws Exception {
    writeRelease(release(exeSha256()), releaseKey);
    assertEquals("2026.12.003", instance.check(exe));

    // Another build in the same place, a second later: the kept answer doesn't hold for it.
    TestExecutables.writeRebuiltEngine(exe, "2026.12.004", RebuiltEngineExecutable.OUTSIDE_LAUNCH);
    Files.setLastModifiedTime(exe, java.nio.file.attribute.FileTime.fromMillis(Files.getLastModifiedTime(exe).toMillis() + 1000));

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testNoReleaseJson() {
    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAnotherKeysSignature() throws Exception {
    writeRelease(release(exeSha256()), KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate());

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAChangedReleaseJson() throws Exception {
    writeRelease(release(exeSha256()), releaseKey);
    Files.writeString(folder.resolve("release.json"), release(exeSha256()).replace("2026.12.003", "2026.12.004"));

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAnExeTheReleaseDoesNotHave() throws Exception {
    writeRelease(release(sha256("another build")), releaseKey);

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testAPackageOrSetupIsNotTheGame() throws Exception {
    // The exe's bytes listed as the release's package and as its setup, not as a game file.
    String json = """
        {"schema": 1, "tag": "2026.12.003", "files": {
          "scfa-engine-2026.12.003-x86.zip": {"package": "windows-x86", "sha256": "%1$s"},
          "scfa-re-setup.exe": {"setup": "windows", "sha256": "%1$s"}}}
        """.formatted(exeSha256());
    writeRelease(json, releaseKey);

    assertThrows(RebuiltEngineRelease.NotOfficialException.class, () -> instance.check(exe));
  }

  @Test
  public void testTheReleaseKeyReads() {
    assertNotNull(RebuiltEngineRelease.decodeKey(RebuiltEngineRelease.RELEASE_KEY));
    assertNotNull(new RebuiltEngineRelease());
  }
}
