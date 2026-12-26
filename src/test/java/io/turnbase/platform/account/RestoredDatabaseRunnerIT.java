package io.turnbase.platform.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.turnbase.platform.PostgresIntegrationTest;
import io.turnbase.platform.SharedApplication;
import io.turnbase.platform.UsesSharedApplication;
import io.turnbase.platform.session.SessionService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** ADR-0025: a deletion made after the backup is repeated on the restored database. */
@UsesSharedApplication
class RestoredDatabaseRunnerIT extends PostgresIntegrationTest {

  @TempDir private Path directory;

  private final AtomicInteger exits = new AtomicInteger();
  private ConfigurableApplicationContext context;
  private JdbcClient jdbcClient;
  private SessionService sessions;

  @BeforeEach
  void bootApplication() {
    context =
        SharedApplication.run(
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
            "--spring.data.redis.url=" + redisUrl());
    jdbcClient = context.getBean(JdbcClient.class);
    sessions = context.getBean(SessionService.class);
  }

  @Test
  void repeatsTheDeletionsEndsEverySessionAndThenTheProcess() throws Exception {
    UUID deleted = user("deleted");
    UUID kept = user("kept");
    String keptToken = sessions.issueSession(kept, null).token();
    // Registered and deleted after the backup: the restored database never knew this one.
    UUID unknown = UUID.randomUUID();

    run(deleted + "\n" + unknown + "\n");

    assertThat(email(deleted)).isEqualTo("gone");
    assertThat(email(kept)).startsWith("kept");
    assertThat(sessions.resolve(keptToken))
        .isEqualTo(new SessionService.Resolution.Invalid("RESTORED"));
    assertThat(exits).hasValue(1);
  }

  @Test
  void aDamagedFileChangesNothingAndIsAnError() throws Exception {
    UUID deleted = user("deleted");

    assertThatThrownBy(() -> run(deleted + "\nnot an account\n"))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(email(deleted)).startsWith("deleted");
    assertThat(exits).hasValue(0);
  }

  @Test
  void isNotPartOfAnOrdinaryStart() {
    assertThat(context.getBeansOfType(RestoredDatabaseRunner.class)).isEmpty();
  }

  private void run(String deletedAccounts) throws Exception {
    Path file = Files.writeString(directory.resolve("deleted-accounts"), deletedAccounts);
    new RestoredDatabaseRunner(
            file, context.getBean(AccountErasureRepository.class), sessions, exits::incrementAndGet)
        .run(new DefaultApplicationArguments());
  }

  private String email(UUID userId) {
    return jdbcClient
        .sql("select coalesce(email, 'gone') from app_user where user_id = :id")
        .param("id", userId)
        .query(String.class)
        .single();
  }

  private UUID user(String name) {
    UUID userId = UUID.randomUUID();
    String unique = name + userId.toString().substring(0, 8);
    jdbcClient
        .sql(
            """
            insert into app_user (user_id, kind, username, username_skeleton, email, email_source)
            values (:id, 'REGISTERED', :name, :name, :email, 'SELF')
            """)
        .param("id", userId)
        .param("name", unique)
        .param("email", unique + "@example.com")
        .update();
    return userId;
  }
}
