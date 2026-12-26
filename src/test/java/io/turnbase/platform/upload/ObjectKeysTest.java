package io.turnbase.platform.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The areas of the object store (ADR-0028). A service's key opens an area, not single files. */
class ObjectKeysTest {

  private static final UUID GAME = UUID.randomUUID();

  @Test
  void eachAreaHasItsOwnPrefix() {
    assertThat(ObjectKeys.bundle(GAME, "1.0.0"))
        .isEqualTo("incoming/" + GAME + "/1.0.0/bundle.zip");
    assertThat(ObjectKeys.published(GAME, "1.0.0", "index.html"))
        .isEqualTo("published/" + GAME + "/1.0.0/index.html");
    assertThat(ObjectKeys.backendJar(GAME, "1.0.0"))
        .isEqualTo("artifacts/" + GAME + "/1.0.0/backend.jar");
  }
}
