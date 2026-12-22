package io.turnbase.platform.room;

import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Runs what players do to one room, in the order it arrived and off the thread that read it ({@code
 * game-sandbox.md} §6 <em>Slow rooms</em>, IMP-M22-10). A start holds the room's lock for as long
 * as the game takes to answer; whoever needs that lock waits here, where the wait costs a virtual
 * thread and delays only this room.
 */
@Component
class RoomLane {

  /** As long as {@link RoomEventExecutor} waits for the lock; whoever waited that long is told. */
  static final Duration MAX_WAIT = Duration.ofMillis(RoomEventExecutor.LOCK_TIMEOUT_MS);

  private final GameCallLanes lanes;

  RoomLane(GameCallLanes lanes) {
    this.lanes = lanes;
  }

  /**
   * Runs {@code command} when its turn comes. Runs {@code refused} instead, at once if too many
   * already wait, or when its turn comes later than {@link #MAX_WAIT}: a player answered long after
   * the fact has given up, and would be surprised by what the command still does.
   */
  void run(UUID roomId, Runnable command, Runnable refused) {
    long arrived = System.nanoTime();
    Runnable inTime =
        () -> {
          if (System.nanoTime() - arrived > MAX_WAIT.toNanos()) {
            refused.run();
          } else {
            command.run();
          }
        };
    if (!lanes.submit(GameCallLanes.Kind.ROOM, roomId, inTime)) {
      refused.run();
    }
  }

  /**
   * Runs {@code change} when its turn comes, however long that takes and however many wait. For a
   * socket that opened or closed: nobody can be told to try that again, and the connection cap
   * bounds how many there are.
   */
  void runAlways(UUID roomId, Runnable change) {
    if (!lanes.submitUnbounded(GameCallLanes.Kind.ROOM, roomId, change)) {
      change.run(); // the instance is shutting down
    }
  }
}
