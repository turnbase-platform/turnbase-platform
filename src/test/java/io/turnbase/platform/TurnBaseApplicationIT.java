package io.turnbase.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringApplicationRunListener;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Boots the real application through its own {@code main}, on ephemeral ports, against a real
 * Postgres. Moved from a unit test to an *IT with IMP-M0-06: Flyway now runs at startup
 * (schema-migrations.md §3), so a full boot needs a real database and belongs in the tier that
 * provides one (conventions.md §3 — "integration tests run migrations").
 *
 * <p>{@code main} launches its own {@link org.springframework.boot.SpringApplication}, outside
 * Spring's test context machinery, so the datasource is passed as a command-line argument rather
 * than through {@code @ServiceConnection} — that annotation only wires a {@code TestContext}, which
 * this test does not create.
 *
 * <p>Closes the application it started. {@code main} registers {@link BrokenInstanceExit}, so one
 * left running ends this JVM, and every test after it, once its Redis container is gone.
 *
 * <p>Keeps its own boot: boot behaviour is what it tests. (IMP-M20-10)
 *
 * <p>Requirements protected: {@code platform-operations.md} FR-DB-001.
 */
class TurnBaseApplicationIT extends PostgresIntegrationTest {

  @Test
  void mainStartsTheApplication() {
    AtomicReference<ConfigurableApplicationContext> started = new AtomicReference<>();
    SpringApplicationRunListener listener =
        new SpringApplicationRunListener() {
          @Override
          public void ready(ConfigurableApplicationContext context, @Nullable Duration timeTaken) {
            started.set(context);
          }
        };

    SpringApplication.withHook(
        application -> listener,
        () ->
            TurnBaseApplication.main(
                new String[] {
                  "--server.port=0",
                  "--management.server.port=0",
                  "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                  "--spring.datasource.username=" + POSTGRES.getUsername(),
                  "--spring.datasource.password=" + POSTGRES.getPassword(),
                  "--turnbase.artifact-store.endpoint=" + OBJECT_STORE.getS3URL(),
                  "--turnbase.artifact-store.bucket=" + ARTIFACT_BUCKET,
                  "--turnbase.artifact-store.access-key=" + OBJECT_STORE.getUserName(),
                  "--turnbase.artifact-store.secret-key=" + OBJECT_STORE.getPassword(),
                  "--turnbase.admin.username=admin",
                  "--turnbase.admin.password=admin",
                  "--spring.data.redis.url=" + redisUrl()
                }));

    try (ConfigurableApplicationContext context = Objects.requireNonNull(started.get())) {
      assertThat(context.isRunning()).isTrue();
    }
  }
}
