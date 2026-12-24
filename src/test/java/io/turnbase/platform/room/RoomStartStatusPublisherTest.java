package io.turnbase.platform.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.turnbase.platform.game.StartPhase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.TaskScheduler;

/** {@code room-websocket.md} § {@code GAME_START_STATUS}: phases, repeats, and when they stop. */
class RoomStartStatusPublisherTest {

  private static final UUID ROOM = UUID.randomUUID();
  private static final Instant START = Instant.parse("2026-12-24T10:00:00Z");

  private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
  private final TaskScheduler scheduler = mock(TaskScheduler.class);
  private final ScheduledFuture<?> repeats = mock(ScheduledFuture.class);
  private final List<Map<?, ?>> sent = new ArrayList<>();
  private final MovableClock clock = new MovableClock();
  private RoomStartStatusPublisher publisher;

  @BeforeEach
  void setUp() {
    doAnswer(
            call -> {
              Map<?, ?> message = call.getArgument(1);
              assertThat(message.get("type")).isEqualTo("GAME_START_STATUS");
              sent.add((Map<?, ?>) message.get("payload"));
              return null;
            })
        .when(messaging)
        .convertAndSend(eq("/topic/room." + ROOM + ".start"), any(Object.class));
    when(scheduler.scheduleAtFixedRate(any(), any(Instant.class), any(Duration.class)))
        .thenAnswer(call -> repeats);
    publisher = new RoomStartStatusPublisher(messaging, scheduler, clock);
  }

  @Test
  void repeatsTheCurrentPhaseWithTheTimeSinceTheStart() {
    RoomStartStatusPublisher.Report report = publisher.starting(ROOM);
    report.phase(StartPhase.LOADING_GAME);
    clock.now = START.plusSeconds(3);
    repeatTask().run();

    assertThat(sent)
        .containsExactly(
            Map.of("phase", "STARTING", "elapsedMs", 0L),
            Map.of("phase", "LOADING_GAME", "elapsedMs", 0L),
            Map.of("phase", "LOADING_GAME", "elapsedMs", 3000L));
  }

  @Test
  void firstRepeatComesAfterOneInterval() {
    publisher.starting(ROOM);

    verify(scheduler)
        .scheduleAtFixedRate(
            any(),
            eq(START.plus(RoomStartStatusPublisher.REPEAT_EVERY)),
            eq(RoomStartStatusPublisher.REPEAT_EVERY));
  }

  @Test
  void aRepeatAlreadyUnderWayWhenTheStartEndsSaysNothing() {
    RoomStartStatusPublisher.Report report = publisher.starting(ROOM);
    Runnable repeat = repeatTask();
    report.close();
    repeat.run();

    verify(repeats).cancel(false);
    assertThat(sent).hasSize(1);
  }

  @Test
  void aFailureIsTheLastWord() {
    RoomStartStatusPublisher.Report report = publisher.starting(ROOM);
    Runnable repeat = repeatTask();
    report.failed("NO_HOST_AVAILABLE");
    repeat.run();
    report.close();

    verify(repeats).cancel(false);
    assertThat(sent).hasSize(2);
    assertThat(sent.get(1))
        .isEqualTo(Map.of("phase", "FAILED", "reason", "NO_HOST_AVAILABLE", "elapsedMs", 0L));
  }

  private Runnable repeatTask() {
    ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
    verify(scheduler).scheduleAtFixedRate(task.capture(), any(Instant.class), any(Duration.class));
    return task.getValue();
  }

  private static final class MovableClock extends Clock {
    private Instant now = START;

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
