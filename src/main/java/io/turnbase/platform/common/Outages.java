package io.turnbase.platform.common;

import io.github.bucket4j.TimeoutException;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisLoadingException;
import java.sql.SQLException;
import java.util.Locale;
import java.util.function.Predicate;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Tells "PostgreSQL or Redis is away" from a fault of our own. The first is answered {@code 503}
 * and passes by itself; the second is answered {@code 500} and needs a developer ({@code
 * error-handling.md}).
 */
public final class Outages {

  private Outages() {}

  /**
   * Whether {@code failure} was caused by a datastore that could not be reached or did not answer.
   */
  public static boolean isOutage(Throwable failure) {
    return anyCause(failure, Outages::isUnreachable);
  }

  /**
   * Whether Redis is the datastore concerned. A command that timed out arrives as Spring's own
   * {@code QueryTimeoutException}, so only a cause names Redis.
   */
  public static boolean concernsRedis(Throwable failure) {
    return anyCause(
        failure, e -> e.getClass().getName().toLowerCase(Locale.ROOT).contains("redis"));
  }

  private static boolean isUnreachable(Throwable e) {
    return switch (e) {
      case DataAccessResourceFailureException ignored -> true;
      case QueryTimeoutException ignored -> true;
      case RecoverableDataAccessException ignored -> true;
      case CannotCreateTransactionException ignored -> true;
      case TimeoutException ignored -> true;
      case RedisLoadingException ignored -> true;
      // Redis answered, and refused the command: a defect of ours, such as a wrong script.
      case RedisCommandExecutionException ignored -> false;
      case RedisException ignored -> true;
      // Class 08 is a connection failure; 57P0x is a server that is stopping or starting.
      case SQLException sql ->
          sql.getSQLState() != null
              && (sql.getSQLState().startsWith("08") || sql.getSQLState().startsWith("57P0"));
      default -> false;
    };
  }

  private static boolean anyCause(Throwable failure, Predicate<Throwable> test) {
    Throwable e = failure;
    // The bound guards against a chain that loops.
    for (int depth = 0; e != null && depth < 20; depth++, e = e.getCause()) {
      if (test.test(e)) {
        return true;
      }
    }
    return false;
  }
}
