package io.turnbase.platform.upload;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Endpoint, bucket and region are the non-secret tunables of local-environment.md §7.9;
 * access/secret key are the platform's own key to the object store (secrets-and-configuration.md
 * §4), bound under the same prefix.
 *
 * @param endpoint the address this service uses
 * @param publicEndpoint the address signed upload URLs name, which a browser must be able to reach
 */
@ConfigurationProperties(prefix = "turnbase.artifact-store")
public record ArtifactStoreProperties(
    String endpoint,
    String publicEndpoint,
    String bucket,
    String region,
    String accessKey,
    String secretKey) {}
