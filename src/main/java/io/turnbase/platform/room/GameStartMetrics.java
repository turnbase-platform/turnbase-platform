package io.turnbase.platform.room;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.turnbase.platform.game.GameSessionService.GameSessionCreationException;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * How game starts end and how many running games were given up ({@code observability.md} §2.3): the
 * signals of the {@code GameStartsFailing} and {@code GameSessionFailureRate} alerts.
 *
 * <p>Every series exists from startup, at zero. Prometheus sees no increase in a series that begins
 * at one, so the first failure would raise no alert otherwise.
 */
@Component
class GameStartMetrics {

  private static final String NO_REASON = "-";

  /** From a warm start to the 30 s within which a Game Host must have the game ready. */
  private static final Duration[] BUCKETS = {
    Duration.ofMillis(250),
    Duration.ofMillis(500),
    Duration.ofSeconds(1),
    Duration.ofSeconds(2),
    Duration.ofSeconds(5),
    Duration.ofSeconds(10),
    Duration.ofSeconds(30)
  };

  private final MeterRegistry registry;
  private final Counter sessionsFailed;

  GameStartMetrics(MeterRegistry registry) {
    this.registry = registry;
    this.sessionsFailed =
        Counter.builder("turnbase.game.sessions.failed")
            .description("Running games ended because the game kept failing (FR-FAIL-003)")
            .register(registry);
    timer("started", NO_REASON);
    for (GameSessionCreationException.Reason reason :
        GameSessionCreationException.Reason.values()) {
      timer("failed", reason.name());
    }
  }

  void started(Duration took) {
    timer("started", NO_REASON).record(took);
  }

  void startFailed(String reason, Duration took) {
    timer("failed", reason).record(took);
  }

  void sessionFailed() {
    sessionsFailed.increment();
  }

  private Timer timer(String outcome, String reason) {
    return Timer.builder("turnbase.game.start")
        .description("From START_GAME to GAME_STARTED, or to the failure")
        .tag("outcome", outcome)
        .tag("reason", reason)
        .serviceLevelObjectives(BUCKETS)
        .register(registry);
  }
}
