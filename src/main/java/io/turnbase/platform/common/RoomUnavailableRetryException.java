package io.turnbase.platform.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code error-handling.md} taxonomy: {@code room-unavailable-retry}, 503 — the room's owning
 * instance could not be reached; the caller must back off and re-run the join flow. The REST half
 * of the one condition {@code room-rest-api.md} §7 and {@code room-websocket.md}'s {@code
 * ROOM_UNAVAILABLE_RETRY} STOMP code both name, deliberately matched.
 */
public class RoomUnavailableRetryException extends DomainException {

  private static final Logger log = LoggerFactory.getLogger(RoomUnavailableRetryException.class);
  private static final long OUTAGE_RETRY_AFTER_MS = 5000;

  private final long retryAfterMs;

  public RoomUnavailableRetryException(String message, long retryAfterMs) {
    super(ProblemType.ROOM_UNAVAILABLE_RETRY, message);
    this.retryAfterMs = retryAfterMs;
  }

  /**
   * For a STOMP command, whose failures no exception handler sees: the refusal itself, or "try
   * again" when PostgreSQL or Redis is away. Anything else is a fault of ours and is thrown on.
   */
  public static RoomUnavailableRetryException orRethrow(RuntimeException failure) {
    if (failure instanceof RoomUnavailableRetryException refusal) {
      return refusal;
    }
    if (Outages.isOutage(failure)) {
      log.warn("a command was refused, a datastore is away: {}", failure.toString());
      return new RoomUnavailableRetryException(
          "The server is not reachable right now. Please try again.", OUTAGE_RETRY_AFTER_MS);
    }
    throw failure;
  }

  public long retryAfterMs() {
    return retryAfterMs;
  }
}
