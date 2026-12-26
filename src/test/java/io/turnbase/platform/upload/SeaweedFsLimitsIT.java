package io.turnbase.platform.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.turnbase.platform.SeaweedFsContainer;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * How the store we run ourselves behaves at its limits (ADR-0028): killed, full, and short of
 * memory. {@link SeaweedFsContainer} always has the 512 MB that the local stack gives it.
 */
class SeaweedFsLimitsIT {

  private static final String BUCKET = "limits";
  private static final int MB = 1024 * 1024;

  @Test
  void dataSurvivesAHardKill() {
    try (var store = new SeaweedFsContainer()) {
      store.start();
      byte[] content = block(1);
      try (S3Client client = clientWithBucket(store)) {
        client.putObject(b -> b.bucket(BUCKET).key("kept"), RequestBody.fromBytes(content));
      }

      store.kill();
      store.startAgain();

      try (S3Client client = client(store)) {
        assertThat(read(client, "kept")).isEqualTo(content);
      }
    }
  }

  @Test
  void aKillDuringAnUploadLeavesNoFile() throws Exception {
    try (var store = new SeaweedFsContainer()) {
      store.start();
      var halfSent = new CountDownLatch(1);
      var killed = new CountDownLatch(1);
      try (S3Client client = clientWithBucket(store)) {
        var body =
            new RepeatedBlock(100L * MB) {
              @Override
              void beforeReading(long position) {
                if (position >= 50L * MB) {
                  halfSent.countDown();
                  await(killed);
                }
              }
            };
        var upload =
            CompletableFuture.runAsync(
                () ->
                    client.putObject(
                        b -> b.bucket(BUCKET).key("cut-off"),
                        RequestBody.fromInputStream(body, 100L * MB)));
        assertThat(halfSent.await(60, TimeUnit.SECONDS)).isTrue();

        store.kill();
        killed.countDown();

        assertThatThrownBy(() -> upload.get(60, TimeUnit.SECONDS))
            .hasCauseInstanceOf(SdkException.class);
      }
      store.startAgain();

      try (S3Client client = client(store)) {
        assertThatThrownBy(() -> client.headObject(b -> b.bucket(BUCKET).key("cut-off")))
            .isInstanceOf(NoSuchKeyException.class);
      }
    }
  }

  @Test
  void aFullDiskRefusesUploadsAndKeepsReading() {
    try (var store = new SeaweedFsContainer().withDataTmpfs(300)) {
      store.start();
      byte[] content = block(50);
      try (S3Client client = clientWithBucket(store)) {
        client.putObject(b -> b.bucket(BUCKET).key("0"), RequestBody.fromBytes(content));

        assertThatThrownBy(
                () -> {
                  for (int i = 1; i <= 8; i++) {
                    String key = Integer.toString(i);
                    client.putObject(
                        b -> b.bucket(BUCKET).key(key), RequestBody.fromBytes(content));
                  }
                })
            .isInstanceOf(SdkException.class);

        assertStillRunning(store);
        assertThat(read(client, "0")).isEqualTo(content);
      }
    }
  }

  @Test
  void aLargeUploadFitsIn512MegabytesOfMemory() {
    try (var store = new SeaweedFsContainer()) {
      store.start();
      try (S3Client client = clientWithBucket(store)) {
        client.putObject(
            b -> b.bucket(BUCKET).key("large"),
            RequestBody.fromInputStream(new RepeatedBlock(256L * MB), 256L * MB));
        assertThat(client.headObject(b -> b.bucket(BUCKET).key("large")).contentLength())
            .isEqualTo(256L * MB);
      }
      assertThat(store.getCurrentContainerInfo().getHostConfig().getMemory()).isEqualTo(512L * MB);
      assertStillRunning(store);
    }
  }

  private static void assertStillRunning(SeaweedFsContainer store) {
    var state = store.getCurrentContainerInfo().getState();
    assertThat(state.getOOMKilled()).as("killed for using too much memory").isFalse();
    assertThat(state.getRunning()).isTrue();
  }

  private static S3Client clientWithBucket(SeaweedFsContainer store) {
    S3Client client = client(store);
    client.createBucket(b -> b.bucket(BUCKET));
    return client;
  }

  private static S3Client client(SeaweedFsContainer store) {
    return S3Client.builder()
        .endpointOverride(URI.create(store.getS3URL()))
        .region(Region.US_EAST_1)
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(store.getUserName(), store.getPassword())))
        .forcePathStyle(true)
        // A retry would hide the failures these tests are about.
        .overrideConfiguration(
            o ->
                o.retryStrategy(AwsRetryStrategy.doNotRetry())
                    .apiCallTimeout(Duration.ofMinutes(2)))
        .build();
  }

  private static byte[] read(S3Client client, String key) {
    return client.getObjectAsBytes(b -> b.bucket(BUCKET).key(key)).asByteArray();
  }

  private static byte[] block(int megabytes) {
    byte[] content = new byte[megabytes * MB];
    new Random(megabytes).nextBytes(content);
    return content;
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(60, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** A large body that does not have to fit in the test's memory. */
  private static class RepeatedBlock extends InputStream {

    private final byte[] block = block(1);
    private final long length;
    private long position;

    RepeatedBlock(long length) {
      this.length = length;
    }

    void beforeReading(long position) {}

    @Override
    public int read() {
      byte[] one = new byte[1];
      return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] target, int offset, int count) {
      if (position == length) {
        return -1;
      }
      beforeReading(position);
      int start = (int) (position % block.length);
      int size = (int) Math.min(Math.min(count, block.length - start), length - position);
      System.arraycopy(block, start, target, offset, size);
      position += size;
      return size;
    }
  }
}
