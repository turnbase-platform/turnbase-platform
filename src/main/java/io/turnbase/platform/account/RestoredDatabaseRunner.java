package io.turnbase.platform.account;

import io.turnbase.platform.session.SessionService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Finishes a restore from a backup (ADR-0025). A restored database is older than the moment it was
 * lost, so an account deleted in between is back, which ADR-0004 does not allow. This repeats every
 * deletion named in the file and ends every session: one that was logged out in between would be
 * open again.
 *
 * <p>{@code deploy/backup/restore.sh} starts the platform once with the property set, before
 * anybody can reach it. The process ends when the work is done. Any failure ends it with an error,
 * and the restore stops there.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty("turnbase.restore.deleted-accounts-file")
class RestoredDatabaseRunner implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(RestoredDatabaseRunner.class);

  private final Path deletedAccounts;
  private final AccountErasureRepository erasure;
  private final SessionService sessions;
  private final Runnable exit;

  @Autowired
  RestoredDatabaseRunner(
      @Value("${turnbase.restore.deleted-accounts-file}") Path deletedAccounts,
      AccountErasureRepository erasure,
      SessionService sessions) {
    this(deletedAccounts, erasure, sessions, () -> System.exit(0));
  }

  RestoredDatabaseRunner(
      Path deletedAccounts,
      AccountErasureRepository erasure,
      SessionService sessions,
      Runnable exit) {
    this.deletedAccounts = deletedAccounts;
    this.erasure = erasure;
    this.sessions = sessions;
    this.exit = exit;
  }

  @Override
  public void run(ApplicationArguments args) throws IOException {
    // All of them are read before the first is deleted: a damaged file changes nothing.
    List<UUID> userIds =
        Files.readAllLines(deletedAccounts).stream()
            .filter(line -> !line.isBlank())
            .map(line -> UUID.fromString(line.strip()))
            .toList();
    for (UUID userId : userIds) {
      erasure.erase(userId, UUID.randomUUID().toString());
    }
    int ended = sessions.revokeAllAfterRestore();
    log.info(
        "restore: {} account deletion(s) repeated, {} session(s) ended", userIds.size(), ended);
    exit.run();
  }
}
