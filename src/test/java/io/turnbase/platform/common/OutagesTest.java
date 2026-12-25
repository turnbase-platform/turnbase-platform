package io.turnbase.platform.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

class OutagesTest {

  @Test
  void aDatastoreThatCannotBeReachedIsAnOutage() {
    assertThat(Outages.isOutage(new RedisConnectionFailureException("refused"))).isTrue();
    assertThat(Outages.isOutage(redisTimeout())).isTrue();
    assertThat(Outages.isOutage(noDatabaseConnection())).isTrue();
    assertThat(Outages.isOutage(new RedisCommandTimeoutException())).isTrue();
    assertThat(Outages.isOutage(new io.github.bucket4j.TimeoutException("slow", 2, 1))).isTrue();
    assertThat(
            Outages.isOutage(
                new TransactionSystemException(
                    "commit", new SQLException("connection lost", "08006"))))
        .isTrue();
  }

  @Test
  void aFaultOfOurOwnIsNot() {
    assertThat(Outages.isOutage(new IllegalStateException("bug"))).isFalse();
    assertThat(
            Outages.isOutage(
                new DataIntegrityViolationException("dup", new SQLException("dup", "23505"))))
        .isFalse();
    assertThat(
            Outages.isOutage(
                new RedisSystemException("bad script", new RedisCommandExecutionException("ERR"))))
        .isFalse();
  }

  @Test
  void aRedisTimeoutNamesRedisAndNotTheDatabase() {
    assertThat(Outages.concernsRedis(redisTimeout())).isTrue();
    assertThat(Outages.concernsRedis(noDatabaseConnection())).isFalse();
  }

  @Test
  void aCommandIsRefusedForNowDuringAnOutageAndAFaultIsThrownOn() {
    assertThat(RoomUnavailableRetryException.orRethrow(redisTimeout()).retryAfterMs()).isPositive();
    RuntimeException bug = new IllegalStateException("bug");
    assertThatThrownBy(() -> RoomUnavailableRetryException.orRethrow(bug)).isSameAs(bug);
  }

  private static RuntimeException redisTimeout() {
    return new QueryTimeoutException("timed out", new RedisCommandTimeoutException());
  }

  private static RuntimeException noDatabaseConnection() {
    return new CannotCreateTransactionException(
        "no connection", new SQLTransientConnectionException("pool"));
  }
}
