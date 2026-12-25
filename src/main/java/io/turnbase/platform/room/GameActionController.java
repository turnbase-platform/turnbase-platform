package io.turnbase.platform.room;

import com.google.protobuf.ByteString;
import io.turnbase.grpc.gamehost.v1.ActionInput;
import io.turnbase.grpc.gamehost.v1.PlayerRef;
import io.turnbase.platform.common.AuthenticatedUser;
import io.turnbase.platform.game.GameInputService;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code websocket.md} § {@code SUBMIT_ACTION} — {@code /app/game.{sessionId}.action}, the acting
 * player's path into {@link GameInputService}. The handler-level admission is authoritative ({@code
 * 03-game-turn.md} §B): the session must be the active session of an In-Progress room and the
 * sender a current, non-spectator player of it, all read from durable room state at handler time.
 * The {@code PlayerRef} handed to the game is built here from that state — a client-supplied
 * identity in the payload is opaque game data and is never read (FR-FA-002, NFR-SEC-001).
 *
 * <p>Lives in the {@code room} package because the participant tables are its internals.
 *
 * <p>The game is called from the session's {@link GameCallLanes lane}, never from the thread that
 * read the frame. An action the lane has no place for is refused with kind {@code BUSY}: the game
 * never sees it, and it is not one of the game's failures.
 *
 * <p>A failed action is never re-dispatched and its sequence is burned (GAME-I3); the acting player
 * is told with a unicast {@code ACTION_REJECTED} carrying the failure <em>kind</em>, never the
 * game's message. Infrastructure outcomes drop the input the same way, with kind {@code
 * UNAVAILABLE}.
 */
@Controller
class GameActionController {

  private static final Logger log = LoggerFactory.getLogger(GameActionController.class);

  private final RoomOutboxRepository repository;
  private final ParticipantCache participants;
  private final GameInputService inputs;
  private final SimpMessagingTemplate messagingTemplate;
  private final JsonMapper objectMapper;
  private final GameCallLanes lanes;

  GameActionController(
      RoomOutboxRepository repository,
      ParticipantCache participants,
      GameInputService inputs,
      SimpMessagingTemplate messagingTemplate,
      JsonMapper objectMapper,
      GameCallLanes lanes) {
    this.repository = repository;
    this.participants = participants;
    this.inputs = inputs;
    this.messagingTemplate = messagingTemplate;
    this.objectMapper = objectMapper;
    this.lanes = lanes;
  }

  @MessageMapping("game.{sessionId}.action")
  void handle(
      @DestinationVariable UUID sessionId,
      @Payload RoomCommandEnvelope envelope,
      Principal principal) {
    if (!(principal instanceof AuthenticatedUser user)) {
      throw new IllegalStateException(
          "a STOMP command reached the handler with no AuthenticatedUser principal");
    }
    if (!"SUBMIT_ACTION".equals(envelope.type())) {
      error(
          principal,
          sessionId,
          envelope,
          "UNKNOWN_COMMAND",
          "Unrecognised command type: " + envelope.type());
      return;
    }
    // One code for "no such active session" and "not in it": which sessions exist is not the
    // caller's to learn.
    RoomRecords.ActingParticipant actor;
    try {
      actor =
          participants
              .viewOf(sessionId, repository::sessionRoomView)
              .flatMap(view -> view.actingParticipant(user.userId()))
              .orElse(null);
    } catch (RuntimeException e) {
      // PostgreSQL is away and the roster is not cached, for instance.
      log.warn("sessionId={} action from {} failed: {}", sessionId, user.userId(), e.toString());
      error(principal, sessionId, envelope.correlationId(), "ACTION_REJECTED", null, "UNAVAILABLE");
      return;
    }
    if (actor == null) {
      error(principal, sessionId, envelope, "NOT_MEMBER", "You are not a player of this session.");
      return;
    }
    if (!"PLAYER".equals(actor.role()) || actor.teamId() == null) {
      error(
          principal, sessionId, envelope, "ROLE_NOT_ELIGIBLE", "Only players can submit actions.");
      return;
    }
    ByteString payload;
    try {
      payload =
          ByteString.copyFrom(
              objectMapper.writeValueAsBytes(envelope.payloadOrEmpty(objectMapper)));
    } catch (JacksonException e) {
      error(principal, sessionId, envelope, "VALIDATION_FAILED", "The action payload is invalid.");
      return;
    }
    ActionInput action =
        ActionInput.newBuilder()
            .setPlayer(
                PlayerRef.newBuilder()
                    .setPlayerId(user.userId().toString())
                    .setDisplayName(actor.username())
                    .setTeamId(actor.teamId().toString()))
            .setPayload(payload)
            .build();
    // Not the envelope: a waiting call would keep the parsed payload alive beside its bytes.
    String correlationId = envelope.correlationId();
    if (!lanes.submit(
        GameCallLanes.Kind.ACTION,
        sessionId,
        () -> submit(principal, user.userId(), sessionId, correlationId, action))) {
      log.warn("sessionId={} action from {} refused: too many waiting", sessionId, user.userId());
      error(principal, sessionId, correlationId, "ACTION_REJECTED", null, "BUSY");
    }
  }

  private void submit(
      Principal principal,
      UUID userId,
      UUID sessionId,
      @Nullable String correlationId,
      ActionInput action) {
    GameInputService.Result result;
    try {
      result = inputs.submitAction(sessionId, action);
    } catch (RuntimeException e) {
      // Redis is away, for instance. The player must learn that the move did not go through.
      log.warn("sessionId={} action from {} failed: {}", sessionId, userId, e.toString());
      error(principal, sessionId, correlationId, "ACTION_REJECTED", null, "UNAVAILABLE");
      return;
    }
    if (result.outcome() != GameInputService.Outcome.DELIVERED) {
      log.warn("sessionId={} action from {} ended {}", sessionId, userId, result.outcome());
      String kind = result.failureKind() == null ? "UNAVAILABLE" : result.failureKind();
      error(principal, sessionId, correlationId, "ACTION_REJECTED", null, kind);
    }
  }

  private void error(
      Principal principal,
      UUID sessionId,
      RoomCommandEnvelope envelope,
      String code,
      @Nullable String message) {
    error(principal, sessionId, envelope.correlationId(), code, message, null);
  }

  private void error(
      Principal principal,
      UUID sessionId,
      @Nullable String correlationId,
      String code,
      @Nullable String message,
      @Nullable String kind) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("correlationId", correlationId);
    payload.put("code", code);
    if (message != null) {
      payload.put("message", message);
    }
    if (kind != null) {
      payload.put("kind", kind);
    }
    payload.put("sessionId", sessionId);
    messagingTemplate.convertAndSendToUser(
        principal.getName(), "/queue/errors", Map.of("type", "ERROR", "payload", payload));
  }
}
