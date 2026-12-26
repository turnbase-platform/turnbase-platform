package io.turnbase.platform.upload;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ArtifactStoreConfigTest {

  /** The browser cannot reach the address the services use inside their network. */
  @Test
  void signedUrlsNameThePublicAddress() {
    var properties =
        new ArtifactStoreProperties(
            "http://object-store:8333", "https://upload.example.test", "b", "us-east-1", "k", "s");

    try (var presigner = new ArtifactStoreConfig().artifactStorePresigner(properties)) {
      URL url =
          presigner
              .presignPutObject(
                  p ->
                      p.signatureDuration(Duration.ofMinutes(1))
                          .putObjectRequest(o -> o.bucket("b").key("incoming/x")))
              .url();

      assertThat(url.getHost()).isEqualTo("upload.example.test");
      assertThat(url.getPath()).isEqualTo("/b/incoming/x");
    }
  }

  @Test
  void theServicesKeepTheirOwnAddress() {
    var properties =
        new ArtifactStoreProperties(
            "http://object-store:8333", "https://upload.example.test", "b", "us-east-1", "k", "s");

    try (var client = new ArtifactStoreConfig().artifactStoreClient(properties)) {
      assertThat(client.serviceClientConfiguration().endpointOverride())
          .hasValueSatisfying(uri -> assertThat(uri).hasHost("object-store"));
    }
  }
}
