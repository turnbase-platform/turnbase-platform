package io.turnbase.platform.room;

import java.util.UUID;

/**
 * {@code data-model.md} §4.2's outbox drain (`room-lifecycle.md` §5.1 duty 4) — the seam between
 * this item's drain loop (allocate-once sequencing, {@code dispatched_at} stamped only on ACK) and
 * the Game Host's {@code ProcessInput}.
 */
interface GameInputDispatcher {

  /** What the drain does with the row after an attempt. */
  enum Delivery {
    /** No further attempt: delivered, rejected by the game, or the session left its room. */
    DONE,
    /** Failed; the row stays and the <em>same</em> sequence is sent again. */
    RETRY,
    /** Never applied, and never will be under this sequence: it needs a new one. */
    OVERTAKEN
  }

  /** A fresh per-session sequence, kept on the row and reused on every retry. */
  long allocateSequence(UUID sessionId);

  /**
   * Failures are returned, never thrown, matching {@code terminateAndCleanup}'s own "never throw to
   * the caller" rule.
   */
  Delivery dispatch(long outboxRowId, UUID sessionId, long sequence, String payloadJson);
}
