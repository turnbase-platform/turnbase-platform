package io.turnbase.platform.game;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Which Game Host serves a session ({@code routing:{sessionId}}), and moving the session off one
 * that is gone (FR-ORCH-005, {@code game-host-internals.md} §9.3). Shared by the two calls that can
 * find the host gone: an input and a sync. They run on lanes of their own, so both can find it at
 * the same moment; the routing is therefore only rewritten while it still names the failed host.
 */
@Component
class SessionRouting {

  private static final Logger log = LoggerFactory.getLogger(SessionRouting.class);

  /**
   * How long one unreachable host is remembered as already counted for a session (§9.4). An
   * instance id is generated at each boot, so a host that restarts is a different one.
   */
  private static final Duration COUNTED_TTL = Duration.ofMinutes(10);

  /** Sets the routing unless somebody else already moved the session; answers nothing then. */
  private static final DefaultRedisScript<String> MOVE =
      new DefaultRedisScript<>(
          """
          local current = redis.call('GET', KEYS[1])
          if current == ARGV[1] then
            redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
            return ARGV[2]
          end
          return false
          """,
          String.class);

  private final HostRegistry registry;
  private final StringRedisTemplate redis;
  private final OrchestrationProperties properties;
  private final Counter moves;

  SessionRouting(
      HostRegistry registry,
      StringRedisTemplate redis,
      OrchestrationProperties properties,
      MeterRegistry meters) {
    this.registry = registry;
    this.redis = redis;
    this.properties = properties;
    this.moves =
        Counter.builder("turnbase.session.moves")
            .description("Games moved off a Game Host that could not be reached")
            .register(meters);
  }

  /** The instance the session is routed to; {@code null} when there is no such session. */
  @Nullable String instanceOf(UUID sessionId) {
    return redis.opsForValue().get("routing:" + sessionId);
  }

  /**
   * The routed host is unreachable, so route the session to another, which restores it from the
   * session record in Redis. Answers the instance to use instead, or empty when there is none: the
   * routing then stays put.
   */
  Optional<String> moveOff(UUID sessionId, String failedInstance) {
    registry.quarantine(failedInstance, properties.leaseTtl());
    String gameKey = redis.opsForValue().get("gamekey:" + sessionId);
    int colon = gameKey == null ? -1 : gameKey.indexOf(':');
    if (gameKey == null || colon < 0) {
      return Optional.empty();
    }
    Optional<String> replacement =
        registry.selectHost(
            gameKey.substring(0, colon), gameKey.substring(colon + 1), failedInstance);
    if (replacement.isEmpty()) {
      log.warn("No host to reassign sessionId={} from {}", sessionId, failedInstance);
      return Optional.empty();
    }
    String moved =
        redis.execute(
            MOVE,
            List.of("routing:" + sessionId),
            failedInstance,
            replacement.get(),
            Long.toString(HostRegistry.KEY_TTL.toSeconds()));
    if (moved == null) {
      return Optional.ofNullable(instanceOf(sessionId));
    }
    moves.increment();
    log.warn("Reassigned sessionId={} from {} to {}", sessionId, failedInstance, moved);
    return Optional.of(moved);
  }

  /**
   * §9.4: whether this is the first time the session finds this host gone. Only that one counts
   * toward the retry limit: a player who tries again during one outage has not found a new fault,
   * whereas a session that loses host after host has.
   */
  boolean firstLossOf(UUID sessionId, String failedInstance) {
    return Boolean.TRUE.equals(
        redis
            .opsForValue()
            .setIfAbsent("hostlost:" + sessionId + ":" + failedInstance, "1", COUNTED_TTL));
  }
}
