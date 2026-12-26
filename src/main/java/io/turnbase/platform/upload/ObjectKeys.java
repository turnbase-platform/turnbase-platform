package io.turnbase.platform.upload;

import java.util.UUID;

/**
 * {@code bundle-format.md} §5.1's three object-key shapes, derivable from {@code (gameId, version)}
 * alone — never from {@code version_id} — so both the upload pipeline and (later) the Game Host
 * fetch path can compute them without a database read.
 */
final class ObjectKeys {

  private ObjectKeys() {}

  static String bundle(UUID gameId, String version) {
    return "incoming/%s/%s/bundle.zip".formatted(gameId, version);
  }

  static String publishedPrefix(UUID gameId, String version) {
    return "published/%s/%s/".formatted(gameId, version);
  }

  static String published(UUID gameId, String version, String archiveRelativePath) {
    return publishedPrefix(gameId, version) + archiveRelativePath;
  }

  static String artifactsPrefix(UUID gameId, String version) {
    return "artifacts/%s/%s/".formatted(gameId, version);
  }

  static String backendJar(UUID gameId, String version) {
    return artifactsPrefix(gameId, version) + "backend.jar";
  }
}
