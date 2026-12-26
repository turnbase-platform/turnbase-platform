package io.turnbase.platform.upload;

import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * The v2 S3 client talks to any S3-compatible store (SeaweedFS by default, ADR-0028) via an
 * endpoint override (file-uploads.md §1) — {@code forcePathStyle} because a store at one plain
 * address has no host name per bucket. {@link ArtifactStoreProperties} is registered by {@code
 * TurnBaseApplication}'s {@code @ConfigurationPropertiesScan}, not here.
 *
 * <p>{@link S3Presigner} (IMP-M4-03) is the pre-signed-PUT half of the same client contract — it
 * needs the identical region and credentials as {@link S3Client}, but names the public address, the
 * one a browser can reach. It is configured alongside the client rather than by {@link
 * S3ArtifactStore} itself.
 */
@Configuration
public class ArtifactStoreConfig {

  @Bean
  public S3Client artifactStoreClient(ArtifactStoreProperties properties) {
    return S3Client.builder()
        .endpointOverride(URI.create(properties.endpoint()))
        .region(Region.of(properties.region()))
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
        .forcePathStyle(true)
        .build();
  }

  @Bean
  public S3Presigner artifactStorePresigner(ArtifactStoreProperties properties) {
    return S3Presigner.builder()
        .endpointOverride(URI.create(properties.publicEndpoint()))
        .region(Region.of(properties.region()))
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
        // Must match S3Client's forcePathStyle(true) above: a presigned URL computed for
        // virtual-hosted-style addressing (bucket.endpoint/key) signs a different canonical
        // request than the path-style URL (endpoint/bucket/key) the client actually PUTs to,
        // which this presigner, without this line, produces by default.
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
        .build();
  }
}
