package io.turnbase.platform.room;

import static io.turnbase.platform.room.RoomCommandPayloads.requireInt;
import static io.turnbase.platform.room.RoomCommandPayloads.requireObject;
import static io.turnbase.platform.room.RoomCommandPayloads.requireString;
import static io.turnbase.platform.room.RoomCommandPayloads.requireUuid;

import io.turnbase.platform.common.AuthenticatedUser;
import io.turnbase.platform.common.RoomUnavailableRetryException;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code room-websocket.md} § Host Commands — {@code /app/room.{roomId}.host}. {@code IMP-M2-05}'s
 * share of the table: {@code ADD_TEAM}, {@code REMOVE_TEAM}, {@code RESIZE_TEAM}, {@code
 * REASSIGN_PLAYER}, {@code ADD_AI_PLAYER}. {@code IMP-M2-06}'s share follows: {@code KICK_PLAYER},
 * {@code CHANGE_PARAMETERS}, {@code START_GAME}, {@code TRANSFER_HOST}.
 *
 * <p>The channel-level {@code principal.id == room.hostId} guard {@code room-websocket.md} §
 * Authorization Model describes as a "fast-fail optimisation only" does not exist for this
 * destination ({@code IMP-M2-02} deferred it); every command below re-verifies host identity
 * itself, under {@link RoomEventExecutor}'s lock, which is the authoritative check the section
 * requires regardless of whether a fast-fail also exists — required here in particular, since a
 * racing {@code TRANSFER_HOST} can change {@code room.hostId} between the two.
 *
 * <p>Every command runs in the {@link RoomLane}, off the thread that read the frame. {@code
 * START_GAME} runs the game's own start code, so its turn there only hands it to a lane of its own
 * ({@link GameCallLanes}): what comes after it is refused while the game hangs, not held.
 */
@Controller
class RoomHostCommandController {

  private static final long RETRY_AFTER_MS = 1_000;

  private final RoomService roomService;
  private final RoomCommandErrorSender errors;
  private final JsonMapper objectMapper;
  private final RoomLane roomLane;
  private final GameCallLanes lanes;

  RoomHostCommandController(
      RoomService roomService,
      RoomCommandErrorSender errors,
      JsonMapper objectMapper,
      RoomLane roomLane,
      GameCallLanes lanes) {
    this.roomService = roomService;
    this.errors = errors;
    this.objectMapper = objectMapper;
    this.roomLane = roomLane;
    this.lanes = lanes;
  }

  @MessageMapping("room.{roomId}.host")
  void handle(
      @DestinationVariable UUID roomId,
      @Payload RoomCommandEnvelope envelope,
      Principal principal) {
    UUID hostUserId = userIdOf(principal);
    Runnable command = () -> execute(roomId, envelope, principal, hostUserId);
    roomLane.run(
        roomId,
        "START_GAME".equals(envelope.type())
            ? () -> {
              if (!lanes.submit(GameCallLanes.Kind.START, roomId, command)) {
                refuse(principal, roomId, envelope, "The room is already starting its game.");
              }
            }
            : command,
        () -> refuse(principal, roomId, envelope, "The room is busy."));
  }

  private void refuse(
      Principal principal, UUID roomId, RoomCommandEnvelope envelope, String message) {
    errors.send(
        principal,
        roomId,
        envelope.correlationId(),
        "ROOM_UNAVAILABLE_RETRY",
        message,
        Map.of("retryAfterMs", RETRY_AFTER_MS));
  }

  private void execute(
      UUID roomId, RoomCommandEnvelope envelope, Principal principal, UUID hostUserId) {
    try {
      dispatch(roomId, envelope, hostUserId);
    } catch (RoomCommandException e) {
      errors.send(
          principal,
          roomId,
          envelope.correlationId(),
          e.code(),
          e.message(),
          e.details().isEmpty() ? Map.of() : Map.of("details", e.details()));
    } catch (RuntimeException failure) {
      RoomUnavailableRetryException e = RoomUnavailableRetryException.orRethrow(failure);
      errors.send(
          principal,
          roomId,
          envelope.correlationId(),
          "ROOM_UNAVAILABLE_RETRY",
          e.detail(),
          Map.of("retryAfterMs", e.retryAfterMs()));
    }
  }

  private void dispatch(UUID roomId, RoomCommandEnvelope envelope, UUID hostUserId) {
    JsonNode payload = envelope.payloadOrEmpty(objectMapper);
    switch (envelope.type()) {
      case "ADD_TEAM" -> {
        String templateName = requireString(payload, "templateName");
        int configuredSize = requireInt(payload, "configuredSize");
        roomService.addTeam(roomId, hostUserId, templateName, configuredSize);
      }
      case "REMOVE_TEAM" -> {
        UUID teamId = requireUuid(payload, "teamId");
        roomService.removeTeam(roomId, hostUserId, teamId);
      }
      case "RESIZE_TEAM" -> {
        UUID teamId = requireUuid(payload, "teamId");
        int newSize = requireInt(payload, "newSize");
        roomService.resizeTeam(roomId, hostUserId, teamId, newSize);
      }
      case "REASSIGN_PLAYER" -> {
        UUID playerId = requireUuid(payload, "playerId");
        UUID toTeamId = requireUuid(payload, "toTeamId");
        roomService.reassignPlayer(roomId, hostUserId, playerId, toTeamId);
      }
      case "ADD_AI_PLAYER" -> roomService.addAiPlayer(roomId, hostUserId);
      case "KICK_PLAYER" -> {
        UUID playerId = requireUuid(payload, "playerId");
        roomService.kickPlayer(roomId, hostUserId, playerId);
        errors.sendKicked(playerId, roomId);
      }
      case "CHANGE_PARAMETERS" -> {
        JsonNode parameters = requireObject(payload, "parameters");
        Map<String, JsonNode> requested = new LinkedHashMap<>();
        parameters.properties().forEach(entry -> requested.put(entry.getKey(), entry.getValue()));
        roomService.changeParameters(roomId, hostUserId, requested);
      }
      case "START_GAME" -> roomService.startGame(roomId, hostUserId);
      case "TRANSFER_HOST" -> {
        UUID newHostId = requireUuid(payload, "newHostId");
        roomService.transferHost(roomId, hostUserId, newHostId);
      }
      default ->
          throw new RoomCommandException(
              "UNKNOWN_COMMAND", "Unrecognised command type: " + envelope.type());
    }
  }

  private static UUID userIdOf(Principal principal) {
    if (principal instanceof AuthenticatedUser user) {
      return user.userId();
    }
    throw new IllegalStateException(
        "a STOMP command reached the handler with no AuthenticatedUser principal — the CONNECT"
            + " handshake must have set one");
  }
}
