package io.turnbase.platform.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@code IMP-M22-10}: what waits for a busy room, what is refused, and what never is. */
@Timeout(20)
class RoomLaneTest {

  private final GameCallLanes lanes = new GameCallLanes();
  private final RoomLane roomLane = new RoomLane(lanes);
  private final UUID room = UUID.randomUUID();
  private final CountDownLatch release = new CountDownLatch(1);
  private final List<String> log = new CopyOnWriteArrayList<>();

  @AfterEach
  void stop() throws InterruptedException {
    release.countDown();
    lanes.stop();
  }

  @Test
  void aFullRoomRefusesACommandAtOnceButNeverAPresenceChange() throws Exception {
    roomLane.run(room, this::hang, this::unexpected);
    for (int i = 0; i < GameCallLanes.MAX_WAITING_COMMANDS; i++) {
      roomLane.run(room, () -> {}, this::unexpected);
    }

    roomLane.run(room, this::unexpected, () -> log.add("refused"));
    roomLane.runAlways(room, () -> log.add("left"));
    assertThat(log).containsExactly("refused");

    release.countDown();
    awaitIdle();
    assertThat(log).containsExactly("refused", "left");
  }

  @Test
  void aCommandWhoseTurnComesTooLateIsRefusedAndAPresenceChangeStillRuns() throws Exception {
    roomLane.run(room, this::hang, this::unexpected);
    roomLane.run(room, this::unexpected, () -> log.add("refused"));
    roomLane.runAlways(room, () -> log.add("left"));
    Thread.sleep(RoomLane.MAX_WAIT.toMillis() + 200);
    assertThat(log).isEmpty();

    release.countDown();
    awaitIdle();
    assertThat(log).containsExactly("refused", "left");
  }

  @Test
  void commandsAndPresenceChangesKeepTheirCommonOrder() throws Exception {
    roomLane.run(room, this::hang, this::unexpected);
    roomLane.runAlways(room, () -> log.add("joined"));
    roomLane.run(room, () -> log.add("command"), this::unexpected);
    roomLane.runAlways(room, () -> log.add("left"));

    release.countDown();
    awaitIdle();
    assertThat(log).containsExactly("joined", "command", "left");
  }

  @Test
  void onAStoppedInstanceCommandsAreRefusedAndPresenceChangesRunHere() throws Exception {
    lanes.stop();

    roomLane.run(room, this::unexpected, () -> log.add("refused"));
    roomLane.runAlways(room, () -> log.add("left"));

    assertThat(log).containsExactly("refused", "left");
  }

  private void unexpected() {
    log.add("unexpected");
  }

  private void hang() {
    try {
      if (!release.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("never released");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void awaitIdle() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (lanes.active() > 0 && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertThat(lanes.active()).isZero();
  }
}
