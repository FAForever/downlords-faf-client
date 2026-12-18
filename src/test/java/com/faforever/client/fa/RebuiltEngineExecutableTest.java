package com.faforever.client.fa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class RebuiltEngineExecutableTest {

  private static final String KEY = RebuiltEngineExecutable.BUILT_IN_NETWORK_KEY;
  private static final String VALUE = RebuiltEngineExecutable.BUILT_IN_NETWORK_GPGNET;

  @TempDir
  public Path tempDirectory;

  @Test
  public void testBuiltInNetwork64Bit() throws Exception {
    assertTrue(RebuiltEngineExecutable.takesBuiltInNetwork(exe(true, VALUE)));
  }

  @Test
  public void testBuiltInNetwork32Bit() throws Exception {
    assertTrue(RebuiltEngineExecutable.takesBuiltInNetwork(exe(false, VALUE)));
  }

  @Test
  public void testOtherValue() throws Exception {
    Path executable = exe(false, "handoff");

    assertEquals(Optional.of("handoff"), RebuiltEngineExecutable.readVersionString(executable, KEY));
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(executable));
  }

  @Test
  public void testNoVersionResource() throws Exception {
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(exe(true, null)));
  }

  @Test
  public void testVarFileInfoBeforeStringFileInfo() throws Exception {
    Path executable = TestExecutables.writeVarFileInfoFirst(tempDirectory.resolve("ForgedAlliance.exe"), VALUE);

    assertTrue(RebuiltEngineExecutable.takesBuiltInNetwork(executable));
  }

  @Test
  public void testNoKey() throws Exception {
    Path executable = TestExecutables.writeWithoutKey(tempDirectory.resolve("ForgedAlliance.exe"));

    assertEquals(Optional.empty(), RebuiltEngineExecutable.readVersionString(executable, KEY));
  }

  @Test
  public void testValueLengthWithoutTerminator() throws Exception {
    Path executable = TestExecutables.writeValueLength(tempDirectory.resolve("ForgedAlliance.exe"), VALUE, 6);

    assertTrue(RebuiltEngineExecutable.takesBuiltInNetwork(executable));
  }

  @Test
  @Timeout(10)
  public void testZeroLengthEntryEndsTheWalk() throws Exception {
    Path executable = TestExecutables.writeZeroLengthEntry(tempDirectory.resolve("ForgedAlliance.exe"), VALUE);

    assertEquals(Optional.empty(), RebuiltEngineExecutable.readVersionString(executable, KEY));
  }

  @Test
  public void testKeyRunningPastItsNodeIsNotMatched() throws Exception {
    // The node's length ends three characters into its key; the rest of the key and the value follow it.
    Path executable = TestExecutables.writeKeyPastItsNode(tempDirectory.resolve("ForgedAlliance.exe"), VALUE, 12);

    assertEquals(Optional.empty(), RebuiltEngineExecutable.readVersionString(executable, KEY));
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(executable));
  }

  @Test
  public void testAValueIsNotReadPastItsNode() throws Exception {
    Path executable = TestExecutables.writeValueRunningIntoNextNode(tempDirectory.resolve("ForgedAlliance.exe"));

    assertEquals(Optional.of("gpgn"), RebuiltEngineExecutable.readVersionString(executable, KEY));
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(executable));
  }

  @Test
  public void testVersionInfoEndingInsideTheValue() throws Exception {
    // The value is followed by its terminating zero and two bytes of padding; 6 bytes less also drops its
    // last character.
    Path executable = TestExecutables.writeVersionInfoCut(tempDirectory.resolve("ForgedAlliance.exe"), VALUE, 6);

    assertEquals(Optional.of(VALUE.substring(0, VALUE.length() - 1)), RebuiltEngineExecutable.readVersionString(executable, KEY));
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(executable));
  }

  @Test
  public void testResourceDirectoryInsideSection() throws Exception {
    Path executable = TestExecutables.writeResourceDirectoryInsideSection(tempDirectory.resolve("ForgedAlliance.exe"), VALUE, 32);

    assertEquals(Optional.of(VALUE), RebuiltEngineExecutable.readVersionString(executable, KEY));
  }

  @Test
  public void testResourcesWithoutVersion() throws Exception {
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(TestExecutables.writeIconOnly(tempDirectory.resolve("ForgedAlliance.exe"))));
  }

  @Test
  public void testResourceOutsideSections() throws Exception {
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(TestExecutables.writeResourceOutsideSections(tempDirectory.resolve("ForgedAlliance.exe"))));
  }

  @Test
  public void testASectionLargerThanTheFileIsNotRead() throws Exception {
    Path executable = TestExecutables.writeSectionLargerThanTheFile(tempDirectory.resolve("ForgedAlliance.exe"));

    assertEquals(Optional.empty(), RebuiltEngineExecutable.readVersionString(executable, KEY));
  }

  @Test
  public void testNoPeSignature() throws Exception {
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(TestExecutables.writeWithoutPeSignature(tempDirectory.resolve("ForgedAlliance.exe"))));
  }

  @Test
  public void testNotAnExecutable() throws Exception {
    Path file = Files.writeString(tempDirectory.resolve("ForgedAlliance.exe"), "not an executable");

    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(file));
  }

  @Test
  public void testNoDosHeader() throws Exception {
    Path file = Files.writeString(tempDirectory.resolve("ForgedAlliance.exe"), "x".repeat(256));

    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(file));
  }

  @Test
  public void testMissingFile() {
    assertFalse(RebuiltEngineExecutable.takesBuiltInNetwork(tempDirectory.resolve("ForgedAlliance.exe")));
  }

  private Path exe(boolean pe32Plus, String productName) throws Exception {
    return TestExecutables.write(tempDirectory.resolve("ForgedAlliance.exe"), pe32Plus, productName);
  }
}
