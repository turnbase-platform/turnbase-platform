package io.turnbase.platform.room;

import io.opentelemetry.context.Context;
import io.turnbase.platform.game.GameInputService;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Delivers {@code game_input_outbox} rows ({@code data-model.md} §4.2): the sweep's duty 4 asks for
 * every session with pending rows, and {@link #onPlayerLeftQueued} asks right after the transaction
 * that wrote a {@code player_left} row commits (IMP-M9-05, CA-05). Both paths follow the same rules
 * — the sequence is kept and reused until the host says it was overtaken, {@code dispatched_at} is
 * stamped on ACK only, and a failure records {@code attempts}/{@code last_error} and leaves the row
 * for the sweep.
 *
 * <p>The game is untrusted and may take the whole dispatch deadline to answer, so neither caller
 * waits for it. An {@code AFTER_COMMIT} listener still holds the committed transaction's connection
 * and, here, the room lock; the sweep serves every room of the instance. Each session is drained on
 * a virtual thread of its own instead, never more than one per session, and with no transaction
 * open across the call ({@code room-lifecycle.md} §4).
 */
@Component
class GameInputOutbox {

  private static final Logger log = LoggerFactory.getLogger(GameInputOutbox.class);

  private static final long SHUTDOWN_GRACE_SECONDS = 2;

  private final RoomOutboxRepository repository;
  private final GameInputDispatcher dispatcher;
  private final ExecutorService executor =
      Executors.newThreadPerTaskExecutor(
          Thread.ofVirtual().name("game-input-outbox-", 0).factory());

  /** Sessions being drained; {@code true} when a row arrived meanwhile and needs another pass. */
  private final ConcurrentMap<UUID, Boolean> draining = new ConcurrentHashMap<>();

  GameInputOutbox(RoomOutboxRepository repository, GameInputDispatcher dispatcher) {
    this.repository = repository;
    this.dispatcher = dispatcher;
  }

  /**
   * The inline attempt. Never throws: the row is already committed, so any failure here is the
   * sweep's to retry. A row the teardown discarded in the meantime is simply not found.
   */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
  void onPlayerLeftQueued(RoomRecords.PlayerLeftQueued event) {
    request(event.sessionId(), true);
  }

  /** The sweep's attempt. A session still being drained is left alone. */
  void drainLater(UUID sessionId) {
    request(sessionId, false);
  }

  private void request(UUID sessionId, boolean newRow) {
    AtomicBoolean start = new AtomicBoolean();
    draining.compute(
        sessionId,
        (id, again) -> {
          start.set(again == null);
          return again != null && (again || newRow);
        });
    if (!start.get()) {
      return;
    }
    Map<String, String> logContext = MDC.getCopyOfContextMap();
    try {
      // The caller's trace and correlation IDs go with the dispatch it caused.
      executor.execute(
          Context.current()
              .wrap(
                  () -> {
                    if (logContext != null) {
                      MDC.setContextMap(logContext);
                    }
                    drain(sessionId);
                  }));
    } catch (RejectedExecutionException e) {
      draining.remove(sessionId);
      log.info("shutting down; the outbox rows of sessionId={} wait for the sweep", sessionId);
    }
  }

  private void drain(UUID sessionId) {
    do {
      try {
        for (RoomRecords.OutboxRow row : repository.pendingOutboxRows(sessionId)) {
          drainOne(row);
        }
      } catch (RuntimeException e) {
        log.warn("outbox dispatch for sessionId={} failed; the sweep retries", sessionId, e);
      }
    } while (draining.computeIfPresent(sessionId, (id, again) -> again ? false : null) != null);
  }

  /** Lets an ordinary dispatch finish; a hung one is abandoned, and its row stays pending. */
  @PreDestroy
  void stop() throws InterruptedException {
    executor.shutdown();
    if (!executor.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)) {
      executor.shutdownNow();
    }
  }

  private void drainOne(RoomRecords.OutboxRow row) {
    // data-model.md §4.2: allocated from the session's `seq:` counter, persisted, reused on every
    // retry, and replaced only once the host has said it was never applied.
    long sequence = row.sequence() != null ? row.sequence() : allocate(row, null);
    GameInputDispatcher.Delivery delivery;
    try {
      delivery = dispatcher.dispatch(row.id(), row.sessionId(), sequence, row.payloadJson());
      for (int overtaken = 1;
          delivery == GameInputDispatcher.Delivery.OVERTAKEN
              && overtaken < GameInputService.MAX_OVERTAKEN;
          overtaken++) {
        sequence = allocate(row, sequence);
        delivery = dispatcher.dispatch(row.id(), row.sessionId(), sequence, row.payloadJson());
      }
    } catch (RuntimeException e) {
      log.warn("outbox row {} dispatch threw", row.id(), e);
      repository.recordOutboxAttemptFailure(
          row.id(), e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
      return;
    }
    if (delivery == GameInputDispatcher.Delivery.DONE) {
      repository.markOutboxDispatched(row.id());
    } else {
      repository.recordOutboxAttemptFailure(row.id(), "dispatch reported " + delivery);
    }
  }

  private long allocate(RoomRecords.OutboxRow row, @Nullable Long previous) {
    return repository.allocateOutboxSequence(
        row.id(), previous, dispatcher.allocateSequence(row.sessionId()));
  }
}
