package io.turnbase.platform.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.turnbase.platform.SeaweedFsContainer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CORSRule;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * What an object store must do before the platform may use it (ADR-0028). Only the S3 API is used,
 * never a feature of one product, so the same test decides about a cloud provider: set {@code
 * OBJECT_STORE_CONTRACT_ENDPOINT}, {@code _BUCKET}, {@code _REGION}, {@code _ACCESS_KEY} and {@code
 * _SECRET_KEY}. Give it an empty bucket of its own, because the test replaces the bucket's CORS
 * rules. Without those variables it starts the store the local stack runs.
 */
class ObjectStoreContractIT {

  private static final String ALLOWED_ORIGIN = "https://turnbase.example";
  private static final String PREFIX = "contract/" + UUID.randomUUID() + "/";
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private static SeaweedFsContainer container;
  private static String endpoint;
  private static String bucket;
  private static S3Client client;
  private static S3Presigner presigner;

  @BeforeAll
  static void connect() {
    endpoint = System.getenv("OBJECT_STORE_CONTRACT_ENDPOINT");
    String accessKey;
    String secretKey;
    Region region;
    if (endpoint == null) {
      container = new SeaweedFsContainer();
      container.start();
      endpoint = container.getS3URL();
      bucket = "contract";
      region = Region.US_EAST_1;
      accessKey = container.getUserName();
      secretKey = container.getPassword();
    } else {
      bucket = System.getenv("OBJECT_STORE_CONTRACT_BUCKET");
      region = Region.of(System.getenv("OBJECT_STORE_CONTRACT_REGION"));
      accessKey = System.getenv("OBJECT_STORE_CONTRACT_ACCESS_KEY");
      secretKey = System.getenv("OBJECT_STORE_CONTRACT_SECRET_KEY");
    }
    var credentials =
        StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
    client =
        S3Client.builder()
            .endpointOverride(URI.create(endpoint))
            .region(region)
            .credentialsProvider(credentials)
            .forcePathStyle(true)
            .build();
    presigner =
        S3Presigner.builder()
            .endpointOverride(URI.create(endpoint))
            .region(region)
            .credentialsProvider(credentials)
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .build();
    if (container != null) {
      client.createBucket(b -> b.bucket(bucket));
    }
  }

  @AfterAll
  static void cleanUp() {
    if (client != null) {
      keysUnder(PREFIX).forEach(key -> client.deleteObject(b -> b.bucket(bucket).key(key)));
      client.close();
      presigner.close();
    }
    if (container != null) {
      container.stop();
    }
  }

  @Test
  void aSignedUploadIsAccepted() throws Exception {
    String key = newKey();
    byte[] content = bytes("the bundle");

    assertThat(send(sign(key, content, Duration.ofMinutes(5)), content).statusCode())
        .isEqualTo(200);

    assertThat(read(key)).isEqualTo(content);
  }

  @Test
  void aSignedUploadOfAnotherSizeIsRefused() throws Exception {
    String key = newKey();
    var signed = sign(key, bytes("the bundle"), Duration.ofMinutes(5));

    assertThat(send(signed, bytes("the bundle and more")).statusCode()).isIn(400, 403);

    assertMissing(key);
  }

  @Test
  void aSignedUploadWithOtherBytesIsRefused() throws Exception {
    String key = newKey();
    var signed = sign(key, bytes("the bundle"), Duration.ofMinutes(5));

    assertThat(send(signed, bytes("THE BUNDLE")).statusCode()).isBetween(400, 499);

    assertMissing(key);
  }

  @Test
  void aSecondUploadToTheSameKeyIsRefused() throws Exception {
    String key = newKey();
    byte[] first = bytes("first");
    byte[] second = bytes("second");
    assertThat(send(sign(key, first, Duration.ofMinutes(5)), first).statusCode()).isEqualTo(200);

    assertThat(send(sign(key, second, Duration.ofMinutes(5)), second).statusCode()).isEqualTo(412);

    assertThat(read(key)).isEqualTo(first);
  }

  @Test
  void anExpiredSignatureIsRefused() throws Exception {
    String key = newKey();
    byte[] content = bytes("too late");
    var signed = sign(key, content, Duration.ofSeconds(1));
    Thread.sleep(3000);

    assertThat(send(signed, content).statusCode()).isEqualTo(403);

    assertMissing(key);
  }

  @Test
  void aRequestWithoutAKeyIsRefused() throws Exception {
    String key = newKey();
    client.putObject(b -> b.bucket(bucket).key(key), RequestBody.fromBytes(bytes("private")));
    URI bucketUrl = URI.create(endpoint + "/" + bucket);
    URI objectUrl = URI.create(bucketUrl + "/" + key);

    assertThat(status(HttpRequest.newBuilder(objectUrl).GET())).isEqualTo(403);
    assertThat(status(HttpRequest.newBuilder(objectUrl).PUT(BodyPublishers.ofString("mine"))))
        .isEqualTo(403);
    assertThat(status(HttpRequest.newBuilder(URI.create(bucketUrl + "?list-type=2")).GET()))
        .isEqualTo(403);
    assertThat(read(key)).isEqualTo(bytes("private"));
  }

  @Test
  void aBrowserFromTheAllowedSiteMayUploadAndNoOther() throws Exception {
    client.putBucketCors(
        b ->
            b.bucket(bucket)
                .corsConfiguration(
                    c ->
                        c.corsRules(
                            CORSRule.builder()
                                .allowedOrigins(ALLOWED_ORIGIN)
                                .allowedMethods("PUT")
                                .allowedHeaders(
                                    "content-type", "x-amz-checksum-sha256", "if-none-match")
                                .build())));

    assertThat(preflight(ALLOWED_ORIGIN).headers().firstValue("Access-Control-Allow-Origin"))
        .contains(ALLOWED_ORIGIN);
    assertThat(
            preflight("https://evil.example").headers().firstValue("Access-Control-Allow-Origin"))
        .isEmpty();
  }

  @Test
  void listingReturnsEveryKeyOfAPrefix() {
    String prefix = PREFIX + "many/";
    Set<String> written =
        IntStream.range(0, 1100).mapToObj(i -> prefix + i).collect(Collectors.toSet());
    written.parallelStream()
        .forEach(k -> client.putObject(b -> b.bucket(bucket).key(k), RequestBody.fromString("x")));
    client.putObject(b -> b.bucket(bucket).key(PREFIX + "many-more"), RequestBody.fromString("x"));

    assertThat(keysUnder(prefix)).hasSize(1100).containsExactlyInAnyOrderElementsOf(written);
  }

  @Test
  void aMissingObjectIsNotFound() {
    assertMissing(newKey());
    assertThatThrownBy(() -> read(newKey())).isInstanceOf(NoSuchKeyException.class);
  }

  private static String newKey() {
    return PREFIX + UUID.randomUUID();
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] read(String key) {
    return client.getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray();
  }

  private static void assertMissing(String key) {
    assertThatThrownBy(() -> client.headObject(b -> b.bucket(bucket).key(key)))
        .isInstanceOf(NoSuchKeyException.class);
  }

  private static List<String> keysUnder(String prefix) {
    return client.listObjectsV2Paginator(b -> b.bucket(bucket).prefix(prefix)).contents().stream()
        .map(S3Object::key)
        .toList();
  }

  private static PresignedPutObjectRequest sign(String key, byte[] content, Duration validFor)
      throws Exception {
    String hash =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(content));
    return presigner.presignPutObject(
        p ->
            p.signatureDuration(validFor)
                .putObjectRequest(
                    o ->
                        o.bucket(bucket)
                            .key(key)
                            .contentLength((long) content.length)
                            .checksumSHA256(hash)
                            .ifNoneMatch("*")));
  }

  /** Sends what a browser would: every signed header, with the length taken from the body. */
  private static HttpResponse<String> send(PresignedPutObjectRequest signed, byte[] body)
      throws IOException, InterruptedException {
    assertThat(signed.signedHeaders())
        .containsKeys("content-length", "x-amz-checksum-sha256", "if-none-match");
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(signed.url().toString()))
            .PUT(BodyPublishers.ofByteArray(body));
    signed.signedHeaders().entrySet().stream()
        .filter(h -> !Set.of("host", "content-length").contains(h.getKey().toLowerCase()))
        .forEach(h -> h.getValue().forEach(value -> request.header(h.getKey(), value)));
    return HTTP.send(request.build(), BodyHandlers.ofString());
  }

  private static int status(HttpRequest.Builder request) throws Exception {
    return HTTP.send(request.build(), BodyHandlers.discarding()).statusCode();
  }

  private static HttpResponse<Void> preflight(String origin) throws Exception {
    return HTTP.send(
        HttpRequest.newBuilder(URI.create(endpoint + "/" + bucket + "/" + newKey()))
            .method("OPTIONS", BodyPublishers.noBody())
            .header("Origin", origin)
            .header("Access-Control-Request-Method", "PUT")
            .header("Access-Control-Request-Headers", "x-amz-checksum-sha256,if-none-match")
            .build(),
        BodyHandlers.discarding());
  }
}
