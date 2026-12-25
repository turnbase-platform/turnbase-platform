package io.turnbase.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;

/** {@code room-lifecycle.md} §1.5 layer 3: a broken instance ends itself. */
class BrokenInstanceExitTest {

  private final AtomicInteger exits = new AtomicInteger();
  private final CountDownLatch exited = new CountDownLatch(1);
  private final CountDownLatch halted = new CountDownLatch(1);

  @Test
  void aBrokenInstanceExitsOnce() throws Exception {
    BrokenInstanceExit listener = listener(Duration.ofHours(1));

    listener.onApplicationEvent(new AvailabilityChangeEvent<>(this, LivenessState.BROKEN));
    listener.onApplicationEvent(new AvailabilityChangeEvent<>(this, LivenessState.BROKEN));

    assertThat(exited.await(5, TimeUnit.SECONDS)).isTrue();
    Thread.sleep(100);
    assertThat(exits).hasValue(1);
    assertThat(halted.getCount()).isEqualTo(1);
  }

  @Test
  void aShutdownThatHangsIsCutShort() throws Exception {
    listener(Duration.ofMillis(50))
        .onApplicationEvent(new AvailabilityChangeEvent<>(this, LivenessState.BROKEN));

    assertThat(halted.await(5, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void anyOtherStateIsIgnored() throws Exception {
    BrokenInstanceExit listener = listener(Duration.ofMillis(1));

    listener.onApplicationEvent(new AvailabilityChangeEvent<>(this, LivenessState.CORRECT));
    listener.onApplicationEvent(
        new AvailabilityChangeEvent<>(this, ReadinessState.REFUSING_TRAFFIC));

    assertThat(exited.await(200, TimeUnit.MILLISECONDS)).isFalse();
    assertThat(halted.getCount()).isEqualTo(1);
  }

  private BrokenInstanceExit listener(Duration longestShutdown) {
    return new BrokenInstanceExit(
        () -> {
          exits.incrementAndGet();
          exited.countDown();
        },
        halted::countDown,
        longestShutdown);
  }
}
