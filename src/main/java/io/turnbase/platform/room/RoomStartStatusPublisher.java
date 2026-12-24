package io.turnbase.platform.room;

import io.turnbase.platform.game.StartPhase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

/**
 * {@code room-websocket.md} § {@code GAME_START_STATUS}: what {@code START_GAME} is doing, told to
 * everyone in the room on {@code /topic/room.{roomId}.start}. Ephemeral and unversioned on purpose
 * — it is not room state, so it neither takes a {@code room.version} nor appears in a snapshot.
 *
 * <p>The current phase is repeated every {@link #REPEAT_EVERY} until the start ends. A repeat tells
 * the lobby that the start is still being worked on, and tells a client that has just connected
 * where it is.
 */
@Component
class RoomStartStatusPublisher {

  static final Duration REPEAT_EVERY = Duration.ofSeconds(3);

  private final SimpMessagingTemplate messagingTemplate;
  private final TaskScheduler scheduler;
  private final GameStartMetrics metrics;
  private final Clock clock;

  @Autowired
  RoomStartStatusPublisher(
      SimpMessagingTemplate messagingTemplate,
      @Qualifier("taskScheduler") TaskScheduler scheduler,
      GameStartMetrics metrics) {
    this(messagingTemplate, scheduler, metrics, Clock.systemUTC());
  }

  RoomStartStatusPublisher(
      SimpMessagingTemplate messagingTemplate,
      TaskScheduler scheduler,
      GameStartMetrics metrics,
      Clock clock) {
    this.messagingTemplate = messagingTemplate;
    this.scheduler = scheduler;
    this.metrics = metrics;
    this.clock = clock;
  }

  /** {@code START_GAME} passed its preconditions and the session is being created. */
  Report starting(UUID roomId) {
    return new Report(roomId);
  }

  /**
   * One start. Nothing is repeated once it is closed or has failed, not even a repeat under way.
   */
  final class Report implements AutoCloseable {

    private final String destination;
    private final Instant startedAt = clock.instant();
    private final ScheduledFuture<?> repeats;
    private String phase = "STARTING";
    private boolean ended;

    private Report(UUID roomId) {
      destination = "/topic/room." + roomId + ".start";
      publish(phase, null);
      repeats =
          scheduler.scheduleAtFixedRate(this::repeat, startedAt.plus(REPEAT_EVERY), REPEAT_EVERY);
    }

    synchronized void phase(StartPhase next) {
      phase = next.name();
      publish(phase, null);
    }

    /** {@code GAME_STARTED} is out: only the time it took is left to record. */
    synchronized void started() {
      close();
      metrics.started(elapsed());
    }

    /** The start was abandoned. Also valid after {@link #close()}. */
    synchronized void failed(String reason) {
      close();
      metrics.startFailed(reason, elapsed());
      publish("FAILED", reason);
    }

    /** The start has ended; its outcome is told by {@code GAME_STARTED} or {@link #failed}. */
    @Override
    public synchronized void close() {
      if (!ended) {
        ended = true;
        repeats.cancel(false);
      }
    }

    private synchronized void repeat() {
      if (!ended) {
        publish(phase, null);
      }
    }

    private Duration elapsed() {
      return Duration.between(startedAt, clock.instant());
    }

    private void publish(String name, @Nullable String reason) {
      Map<String, Object> payload = new HashMap<>();
      payload.put("phase", name);
      payload.put("elapsedMs", elapsed().toMillis());
      if (reason != null) {
        payload.put("reason", reason);
      }
      messagingTemplate.convertAndSend(
          destination, (Object) Map.of("type", "GAME_START_STATUS", "payload", payload));
    }
  }
}
