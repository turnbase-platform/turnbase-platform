package io.turnbase.platform.upload;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.turnbase.platform.PostgresIntegrationTest;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;

/**
 * Proves the bucket assertion (local-environment.md §5) against a real object store —
 * conventions.md §3: Testcontainers, never a hand-started stack.
 *
 * <p>Requirements protected: {@code game-development-experience.md} FR-UPLOAD-001.
 */
class ArtifactBucketReadinessCheckIT extends PostgresIntegrationTest {

  private S3Client client() {
    return S3Client.builder()
        .endpointOverride(URI.create(OBJECT_STORE.getS3URL()))
        .region(Region.US_EAST_1)
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(OBJECT_STORE.getUserName(), OBJECT_STORE.getPassword())))
        .forcePathStyle(true)
        .build();
  }

  @Test
  void succeedsWhenTheBucketExists() {
    try (S3Client client = client()) {
      client.createBucket(CreateBucketRequest.builder().bucket("turnbase-bundles-present").build());
      var check =
          new ArtifactBucketReadinessCheck(
              client,
              new ArtifactStoreProperties(
                  OBJECT_STORE.getS3URL(),
                  OBJECT_STORE.getS3URL(),
                  "turnbase-bundles-present",
                  "us-east-1",
                  OBJECT_STORE.getUserName(),
                  OBJECT_STORE.getPassword()));

      assertThatCode(() -> check.run(new DefaultApplicationArguments())).doesNotThrowAnyException();
    }
  }

  @Test
  void failsStartupNamingTheMissingBucket() {
    try (S3Client client = client()) {
      var check =
          new ArtifactBucketReadinessCheck(
              client,
              new ArtifactStoreProperties(
                  OBJECT_STORE.getS3URL(),
                  OBJECT_STORE.getS3URL(),
                  "does-not-exist",
                  "us-east-1",
                  OBJECT_STORE.getUserName(),
                  OBJECT_STORE.getPassword()));

      assertThatThrownBy(() -> check.run(new DefaultApplicationArguments()))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("does-not-exist")
          .hasMessageContaining("TURNBASE_ARTIFACT_STORE_BUCKET");
    }
  }
}
