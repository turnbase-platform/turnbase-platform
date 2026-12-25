package io.turnbase.platform;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.context.ApplicationListener;

/**
 * Ends the process once the instance has declared itself broken ({@code room-lifecycle.md} §1.5
 * layer 3), so that whatever started it starts a new one. A failed liveness probe alone is not
 * enough: Kubernetes acts on it after a minute, Docker Compose never does.
 *
 * <p>Registered by {@link TurnBaseApplication#main} and nowhere else, so an application context
 * booted by a test never ends the test's JVM.
 */
class BrokenInstanceExit implements ApplicationListener<AvailabilityChangeEvent<?>> {

  private static final Logger log = LoggerFactory.getLogger(BrokenInstanceExit.class);

  /** A shutdown that waits for something that never answers must not keep the process up. */
  private static final Duration LONGEST_SHUTDOWN = Duration.ofSeconds(15);

  private final Runnable exit;
  private final Runnable halt;
  private final Duration longestShutdown;
  private final AtomicBoolean leaving = new AtomicBoolean();

  BrokenInstanceExit() {
    this(() -> System.exit(1), () -> Runtime.getRuntime().halt(1), LONGEST_SHUTDOWN);
  }

  BrokenInstanceExit(Runnable exit, Runnable halt, Duration longestShutdown) {
    this.exit = exit;
    this.halt = halt;
    this.longestShutdown = longestShutdown;
  }

  @Override
  public void onApplicationEvent(AvailabilityChangeEvent<?> event) {
    if (event.getState() != LivenessState.BROKEN || !leaving.compareAndSet(false, true)) {
      return;
    }
    log.error("This instance is broken and ends itself; it must be started again");
    Thread.ofPlatform()
        .daemon()
        .name("broken-exit-watchdog")
        .start(
            () -> {
              try {
                Thread.sleep(longestShutdown);
                halt.run();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    // Not on the publishing thread: that one belongs to a scheduler the shutdown waits for.
    Thread.ofPlatform().name("broken-exit").start(exit);
  }
}
