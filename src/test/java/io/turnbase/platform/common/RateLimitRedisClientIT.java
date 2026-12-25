package io.turnbase.platform.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.api.StatefulRedisConnection;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslStoreBundle;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * IMP-M22-12: a hosted Redis takes TLS only, and often a named user. The rate limiter has its own
 * client, so it must honour both as Spring's does ({@code local-environment.md} §7.9).
 */
@Testcontainers
class RateLimitRedisClientIT {

  private static final String STORE_PASSWORD = "changeit";

  private static final KeyStore KEYS = selfSignedLocalhost();

  // Port 0 turns the plaintext listener off.
  @Container
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:7-alpine")
          .withCopyToContainer(Transferable.of(pem("PRIVATE KEY", privateKey()), 0644), "/key.pem")
          .withCopyToContainer(Transferable.of(pem("CERTIFICATE", certificate()), 0644), "/crt.pem")
          .withCommand(
              "redis-server --port 0 --tls-port 6379 --tls-cert-file /crt.pem --tls-key-file"
                  + " /key.pem --tls-auth-clients no --user default off --user turnbase on >secret"
                  + " ~* &* +@all")
          .withExposedPorts(6379);

  private static @Nullable SslBundle trusted;

  @BeforeAll
  static void trustTheCertificate() throws Exception {
    KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
    trustStore.load(null, null);
    trustStore.setCertificateEntry("redis", KEYS.getCertificate("redis"));
    trusted = SslBundle.of(SslStoreBundle.of(null, null, trustStore));
  }

  @Test
  void connectsOverTlsAsTheNamedUser() {
    assertThat(whoAmI(details("turnbase", trusted))).isEqualTo("turnbase");
  }

  @Test
  void refusesACertificateItDoesNotTrust() {
    assertThatThrownBy(() -> whoAmI(details("turnbase", SslBundle.systemDefault())))
        .isInstanceOf(RedisConnectionException.class);
  }

  private static String whoAmI(DataRedisConnectionDetails details) {
    RedisClient client =
        new RedisRateLimiterConfig().rateLimitRedisClient(details, Duration.ofSeconds(3));
    try (StatefulRedisConnection<String, String> connection = client.connect()) {
      return connection.sync().aclWhoami();
    } finally {
      client.shutdown();
    }
  }

  private static DataRedisConnectionDetails details(String username, @Nullable SslBundle bundle) {
    return new DataRedisConnectionDetails() {
      @Override
      public String getUsername() {
        return username;
      }

      @Override
      public String getPassword() {
        return "secret";
      }

      @Override
      public @Nullable SslBundle getSslBundle() {
        return bundle;
      }

      @Override
      public Standalone getStandalone() {
        return Standalone.of("localhost", REDIS.getMappedPort(6379));
      }
    };
  }

  private static KeyStore selfSignedLocalhost() {
    try {
      Path store = Files.createTempDirectory("redis-tls").resolve("keys.p12");
      String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
      Process process =
          new ProcessBuilder(
                  List.of(
                      keytool,
                      "-genkeypair",
                      "-alias",
                      "redis",
                      "-keyalg",
                      "RSA",
                      "-dname",
                      "CN=localhost",
                      "-ext",
                      "san=dns:localhost",
                      "-storetype",
                      "PKCS12",
                      "-storepass",
                      STORE_PASSWORD,
                      "-keystore",
                      store.toString()))
              .inheritIO()
              .start();
      assertThat(process.waitFor()).isZero();
      KeyStore keys = KeyStore.getInstance("PKCS12");
      try (InputStream in = Files.newInputStream(store)) {
        keys.load(in, STORE_PASSWORD.toCharArray());
      }
      return keys;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] privateKey() {
    try {
      return KEYS.getKey("redis", STORE_PASSWORD.toCharArray()).getEncoded();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] certificate() {
    try {
      return KEYS.getCertificate("redis").getEncoded();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN %s-----\n%s\n-----END %s-----\n"
        .formatted(type, Base64.getMimeEncoder().encodeToString(der), type);
  }
}
