package io.turnbase.platform.room;

import static org.assertj.core.api.Assertions.assertThat;

import io.turnbase.platform.room.GameCallLanes.Kind;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.MDC;

/** {@code IMP-M22-09}: one lane per session and kind, in order, bounded, independent. */
@Timeout(20)
class GameCallLanesTest {

  private final GameCallLanes lanes = new GameCallLanes();
  private final UUID session = UUID.randomUUID();
  private final CountDownLatch release = new CountDownLatch(1);

  @AfterEach
  void stop() throws InterruptedException {
    release.countDown();
    lanes.stop();
    MDC.clear();
  }

  @Test
  void callsOfOneLaneRunOneAtATimeInTheOrderSubmitted() throws Exception {
    List<Integer> order = new CopyOnWriteArrayList<>();
    AtomicInteger running = new AtomicInteger();
    AtomicInteger most = new AtomicInteger();
    assertThat(lanes.submit(Kind.ACTION, session, this::hang)).isTrue();

    for (int i = 0; i < GameCallLanes.MAX_WAITING_ACTIONS; i++) {
      int n = i;
      assertThat(
              lanes.submit(
                  Kind.ACTION,
                  session,
                  () -> {
                    most.accumulateAndGet(running.incrementAndGet(), Math::max);
                    Thread.yield();
                    order.add(n);
                    running.decrementAndGet();
                  }))
          .isTrue();
    }
    release.countDown();
    awaitIdle();

    assertThat(order).hasSize(GameCallLanes.MAX_WAITING_ACTIONS).isSorted();
    assertThat(most).hasValue(1);
  }

  @Test
  void aFullLaneRefusesAndTheOthersDoNotNotice() throws Exception {
    CountDownLatch others = new CountDownLatch(2);
    lanes.submit(Kind.ACTION, session, this::hang);
    for (int i = 0; i < GameCallLanes.MAX_WAITING_ACTIONS; i++) {
      assertThat(lanes.submit(Kind.ACTION, session, () -> {})).isTrue();
    }

    AtomicInteger refused = new AtomicInteger();
    assertThat(lanes.submit(Kind.ACTION, session, refused::incrementAndGet)).isFalse();
    assertThat(lanes.submit(Kind.SYNC, session, others::countDown)).isTrue();
    assertThat(lanes.submit(Kind.ACTION, UUID.randomUUID(), others::countDown)).isTrue();

    assertThat(others.await(5, TimeUnit.SECONDS)).isTrue();
    release.countDown();
    awaitIdle();
    assertThat(refused).hasValue(0);
    assertThat(lanes.submit(Kind.ACTION, session, () -> {})).as("room again").isTrue();
  }

  @Test
  void aCallThatThrowsDoesNotStrandTheOnesBehindIt() throws Exception {
    CountDownLatch ran = new CountDownLatch(1);
    lanes.submit(
        Kind.ACTION,
        session,
        () -> {
          hang();
          throw new IllegalStateException("boom");
        });
    lanes.submit(Kind.ACTION, session, ran::countDown);
    release.countDown();

    assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
    awaitIdle();
  }

  @Test
  void eachCallCarriesItsOwnCallersLogContext() throws Exception {
    List<String> seen = new CopyOnWriteArrayList<>();
    lanes.submit(Kind.ACTION, session, this::hang);
    MDC.put("correlationId", "first");
    lanes.submit(Kind.ACTION, session, () -> seen.add(String.valueOf(MDC.get("correlationId"))));
    MDC.clear();
    lanes.submit(Kind.ACTION, session, () -> seen.add(String.valueOf(MDC.get("correlationId"))));
    release.countDown();
    awaitIdle();

    assertThat(seen).containsExactly("first", "null");
  }

  @Test
  void aStoppedInstanceRefuses() throws Exception {
    lanes.stop();

    assertThat(lanes.submit(Kind.ACTION, session, () -> {})).isFalse();
    assertThat(lanes.active()).isZero();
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
    assertThat(lanes.active()).as("an idle lane leaves nothing behind").isZero();
  }
}
