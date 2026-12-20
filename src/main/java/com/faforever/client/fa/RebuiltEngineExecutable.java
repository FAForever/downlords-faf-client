package com.faforever.client.fa;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Reads what the rebuilt engine says about itself in its exe's version resource. Both it and the original
 * game are named ForgedAlliance.exe, so the client can't tell them apart by name. The file is parsed here rather than
 * through Windows, as the client also runs on Linux.
 */
@Slf4j
@UtilityClass
public class RebuiltEngineExecutable {

  /**
   * The version resource string a build sets to {@link #BUILT_IN_NETWORK_GPGNET} when it takes {@code /gpgnet} together
   * with {@code /nativenet}: it runs the peer links itself while the client serves GPGNet.
   */
  public final String BUILT_IN_NETWORK_KEY = "ScfaNativeNetwork";
  public final String BUILT_IN_NETWORK_GPGNET = "gpgnet";
  private final int RT_VERSION = 16;
  // A version resource node's length, value length and type, before its key.
  private final int NODE_HEADER_BYTES = 6;
  // Far above any version resource; a resource section larger than this isn't read.
  private final int MAX_RESOURCE_SECTION_BYTES = 16 * 1024 * 1024;

  /** Whether this exe can run the game's own network while the client serves GPGNet, instead of an ICE adapter. */
  public boolean takesBuiltInNetwork(Path executable) {
    return readVersionString(executable, BUILT_IN_NETWORK_KEY).map(BUILT_IN_NETWORK_GPGNET::equals).orElse(false);
  }

  /** A string from the exe's version resource, or empty when the file has none of that name or can't be read. */
  public Optional<String> readVersionString(Path executable, String key) {
    try (FileChannel channel = FileChannel.open(executable)) {
      ByteBuffer versionInfo = readVersionResource(channel);
      return versionInfo == null ? Optional.empty() : findString(versionInfo, key);
    } catch (IOException | RuntimeException e) {
      log.debug("Could not read the version resource of `{}`", executable, e);
      return Optional.empty();
    }
  }

  private ByteBuffer readVersionResource(FileChannel channel) throws IOException {
    ByteBuffer dosHeader = read(channel, 0, 64);
    if (dosHeader.getShort(0) != 0x5A4D) {
      return null;
    }
    int peOffset = dosHeader.getInt(0x3C);
    ByteBuffer fileHeader = read(channel, peOffset, 24);
    if (fileHeader.getInt(0) != 0x4550) {
      return null;
    }
    int sectionCount = Short.toUnsignedInt(fileHeader.getShort(6));
    int optionalHeaderSize = Short.toUnsignedInt(fileHeader.getShort(20));
    ByteBuffer optionalHeader = read(channel, peOffset + 24, optionalHeaderSize);
    int dataDirectories = optionalHeader.getShort(0) == 0x20B ? 112 : 96;
    int resourceRva = optionalHeader.getInt(dataDirectories + 2 * 8);

    ByteBuffer sections = read(channel, peOffset + 24 + optionalHeaderSize, sectionCount * 40);
    for (int section = 0; section < sectionCount; section++) {
      int virtualAddress = sections.getInt(section * 40 + 12);
      int rawSize = sections.getInt(section * 40 + 16);
      if (resourceRva >= virtualAddress && resourceRva < virtualAddress + rawSize) {
        long rawOffset = Integer.toUnsignedLong(sections.getInt(section * 40 + 20));
        if (rawSize > MAX_RESOURCE_SECTION_BYTES || rawOffset + rawSize > channel.size()) {
          return null;
        }
        ByteBuffer resources = read(channel, rawOffset, rawSize);
        return findVersionInfo(resources, resourceRva - virtualAddress, virtualAddress);
      }
    }
    return null;
  }

  private ByteBuffer findVersionInfo(ByteBuffer resources, int rootDirectory, int virtualAddress) {
    int entry = findDirectoryEntry(resources, rootDirectory, rootDirectory, RT_VERSION);
    for (int level = 0; entry >= 0 && level < 2; level++) {
      entry = findDirectoryEntry(resources, rootDirectory, entry, -1);
    }
    if (entry < 0) {
      return null;
    }
    int dataRva = resources.getInt(entry);
    int dataSize = resources.getInt(entry + 4);
    return resources.slice(dataRva - virtualAddress, dataSize).order(ByteOrder.LITTLE_ENDIAN);
  }

  /**
   * The offset in the section of what the directory entry with this id points to, or of the first entry's for id -1; -1
   * if there is none. Entries point relative to the root directory, which need not start the section.
   */
  private int findDirectoryEntry(ByteBuffer resources, int rootDirectory, int directory, int id) {
    int entryCount = Short.toUnsignedInt(resources.getShort(directory + 12))
        + Short.toUnsignedInt(resources.getShort(directory + 14));
    for (int i = 0; i < entryCount; i++) {
      int entry = directory + 16 + i * 8;
      if (id == -1 || resources.getInt(entry) == id) {
        return rootDirectory + (resources.getInt(entry + 4) & 0x7FFFFFFF);
      }
    }
    return -1;
  }

  /**
   * VS_VERSIONINFO holds StringFileInfo, which holds one string table per language, which holds the strings.
   */
  private Optional<String> findString(ByteBuffer versionInfo, String wanted) {
    for (int fileInfo = firstChild(versionInfo, 0); fileInfo < end(versionInfo, 0); fileInfo = next(versionInfo, fileInfo)) {
      if (!"StringFileInfo".equals(key(versionInfo, fileInfo))) {
        continue;
      }
      for (int table = firstChild(versionInfo, fileInfo); table < end(versionInfo, fileInfo); table = next(versionInfo, table)) {
        for (int string = firstChild(versionInfo, table); string < end(versionInfo, table); string = next(versionInfo, string)) {
          if (wanted.equals(key(versionInfo, string))) {
            return Optional.of(value(versionInfo, string));
          }
        }
      }
    }
    return Optional.empty();
  }

  /**
   * A node's key, or null when the node is shorter than its header or its key doesn't end inside the node: the scan
   * never reads past the node's declared length.
   */
  private String key(ByteBuffer versionInfo, int node) {
    int keyStart = node + NODE_HEADER_BYTES;
    int nodeEnd = end(versionInfo, node);
    StringBuilder key = new StringBuilder();
    for (int i = keyStart; i + 1 < nodeEnd; i += 2) {
      char c = versionInfo.getChar(i);
      if (c == 0) {
        return key.toString();
      }
      key.append(c);
    }
    return null;
  }

  /** Where a node's value starts, after its key; past the node's end when the node has no valid key. */
  private int valueStart(ByteBuffer versionInfo, int node) {
    String key = key(versionInfo, node);
    return key == null ? end(versionInfo, node) : align(node + NODE_HEADER_BYTES + (key.length() + 1) * 2);
  }

  /** A string node's value, read no further than its declared value length or the node's end. */
  private String value(ByteBuffer versionInfo, int node) {
    int start = valueStart(versionInfo, node);
    int charsInNode = Math.max(0, (end(versionInfo, node) - start) / 2);
    return text(versionInfo, start, Math.min(Short.toUnsignedInt(versionInfo.getShort(node + 2)), charsInNode));
  }

  private int firstChild(ByteBuffer versionInfo, int node) {
    int valueLength = Short.toUnsignedInt(versionInfo.getShort(node + 2));
    int valueBytes = versionInfo.getShort(node + 4) == 1 ? valueLength * 2 : valueLength;
    return align(valueStart(versionInfo, node) + valueBytes);
  }

  private int end(ByteBuffer versionInfo, int node) {
    return Math.min(node + Short.toUnsignedInt(versionInfo.getShort(node)), versionInfo.limit());
  }

  /** The next sibling; a node shorter than its own header ends the walk, as its length can't be trusted. */
  private int next(ByteBuffer versionInfo, int node) {
    int length = Short.toUnsignedInt(versionInfo.getShort(node));
    return length < NODE_HEADER_BYTES ? versionInfo.limit() : align(node + length);
  }

  private String text(ByteBuffer versionInfo, int offset, int maxChars) {
    StringBuilder text = new StringBuilder();
    for (int i = offset; text.length() < maxChars && i + 1 < versionInfo.limit(); i += 2) {
      char c = versionInfo.getChar(i);
      if (c == 0) {
        break;
      }
      text.append(c);
    }
    return text.toString();
  }

  private int align(int offset) {
    return (offset + 3) & ~3;
  }

  private ByteBuffer read(FileChannel channel, long position, int size) throws IOException {
    ByteBuffer buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    while (buffer.hasRemaining()) {
      if (channel.read(buffer, position + buffer.position()) < 0) {
        throw new EOFException();
      }
    }
    return buffer.flip();
  }
}
