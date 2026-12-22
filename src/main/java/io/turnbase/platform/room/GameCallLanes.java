package io.turnbase.platform.room;

import io.opentelemetry.context.Context;
import jakarta.annotation.PreDestroy;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Runs the calls players make into their game, and what waits for such a call ({@code
 * game-sandbox.md} §6 <em>Slow rooms</em>, IMP-M22-09, IMP-M22-10). A game is untrusted and may
 * take the whole call limit to answer, so the thread that read the player's frame never waits for
 * it: that thread is shared with every other room.
 *
 * <p>Each session has one lane per {@link Kind}. A lane runs its calls one at a time in the order
 * they were submitted, on a virtual thread that exists only while there is something to run, so a
 * hanging game costs a few virtual threads and delays only itself. What may wait in a lane is
 * bounded, and the excess is refused at once. The bound is per session and not per instance: a
 * shared one would let hanging games use up the places of the others.
 */
@Component
class GameCallLanes {

  private static final Logger log = LoggerFactory.getLogger(GameCallLanes.class);

  /** Above the rate limiter's burst for one player; at 256 KB an action, 4 MB for a session. */
  static final int MAX_WAITING_ACTIONS = 16;

  /** Every viewer of a room syncs when its game starts; the requests carry no payload. */
  static final int MAX_WAITING_SYNCS = 64;

  static final int MAX_WAITING_STARTS = 2;

  /** Room commands and chat of everybody in the room; at 8 KB each, 512 KB for a room. */
  static final int MAX_WAITING_COMMANDS = 64;

  private static final long SHUTDOWN_GRACE_SECONDS = 2;

  enum Kind {
    /** {@code SUBMIT_ACTION}, keyed by session. */
    ACTION(MAX_WAITING_ACTIONS),
    /** {@code REQUEST_GAME_SYNC}, keyed by session. */
    SYNC(MAX_WAITING_SYNCS),
    /** {@code START_GAME}, keyed by room: there is no session yet. */
    START(MAX_WAITING_STARTS),
    /** Everything else that needs the room's lock, keyed by room. Use {@link RoomLane}. */
    ROOM(MAX_WAITING_COMMANDS);

    private final int maxWaiting;

    Kind(int maxWaiting) {
      this.maxWaiting = maxWaiting;
    }
  }

  private record Lane(Kind kind, UUID id) {}

  private final ExecutorService executor =
      Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("game-call-", 0).factory());

  /** The calls waiting in each lane that has one running; a lane with none running has no entry. */
  private final ConcurrentMap<Lane, Queue<Runnable>> waiting = new ConcurrentHashMap<>();

  /**
   * Hands {@code call} to the lane and returns. {@code false} if the lane is full or the instance
   * is shutting down: the call will not run, and telling the player is the caller's to do.
   */
  boolean submit(Kind kind, UUID id, Runnable call) {
    return submit(kind, id, call, kind.maxWaiting);
  }

  /** {@link #submit} without a bound; {@code false} only if the instance is shutting down. */
  boolean submitUnbounded(Kind kind, UUID id, Runnable call) {
    return submit(kind, id, call, Integer.MAX_VALUE);
  }

  private boolean submit(Kind kind, UUID id, Runnable call, int maxWaiting) {
    Lane lane = new Lane(kind, id);
    Runnable traced = withCallersContext(call);
    AtomicReference<Placement> placement = new AtomicReference<>(Placement.REFUSED);
    waiting.compute(
        lane,
        (l, queue) -> {
          if (queue == null) {
            placement.set(Placement.FIRST);
            return new ArrayDeque<>();
          }
          if (queue.size() < maxWaiting) {
            placement.set(Placement.WAITING);
            queue.add(traced);
          }
          return queue;
        });
    if (placement.get() == Placement.FIRST) {
      try {
        executor.execute(() -> run(lane, traced));
      } catch (RejectedExecutionException e) {
        waiting.remove(lane);
        return false;
      }
    }
    return placement.get() != Placement.REFUSED;
  }

  private enum Placement {
    FIRST,
    WAITING,
    REFUSED
  }

  private void run(Lane lane, Runnable first) {
    Runnable call = first;
    while (call != null) {
      try {
        call.run();
      } catch (RuntimeException | Error e) {
        // One failed call must not strand the ones behind it.
        log.error("{} call of {} failed", lane.kind(), lane.id(), e);
      }
      call = nextOf(lane);
    }
  }

  /**
   * The next call, or {@code null} after closing the lane; one step, so no submit falls between.
   */
  private @Nullable Runnable nextOf(Lane lane) {
    AtomicReference<@Nullable Runnable> next = new AtomicReference<>();
    waiting.computeIfPresent(
        lane,
        (l, queue) -> {
          next.set(queue.poll());
          return next.get() == null ? null : queue;
        });
    return next.get();
  }

  /** The caller's trace and correlation IDs go with the call it caused. */
  private static Runnable withCallersContext(Runnable call) {
    Map<String, String> logContext = MDC.getCopyOfContextMap();
    return Context.current()
        .wrap(
            () -> {
              if (logContext != null) {
                MDC.setContextMap(logContext);
              }
              try {
                call.run();
              } finally {
                MDC.clear();
              }
            });
  }

  /** Lanes that have a call running. */
  int active() {
    return waiting.size();
  }

  /** Lets ordinary calls finish; a hung one is abandoned. */
  @PreDestroy
  void stop() throws InterruptedException {
    executor.shutdown();
    if (!executor.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
      executor.shutdownNow();
    }
  }
}
