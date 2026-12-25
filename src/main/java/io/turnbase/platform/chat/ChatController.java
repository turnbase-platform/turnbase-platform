package io.turnbase.platform.chat;

import io.turnbase.platform.common.AuthenticatedUser;
import io.turnbase.platform.common.RoomUnavailableRetryException;
import io.turnbase.platform.room.RoomChatPort;
import java.security.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

/**
 * {@code room-chat-websocket.md} § Client→Server: {@code SEND_CHAT_MESSAGE} on {@code
 * /app/room.{roomId}.chat}. Mirrors {@code room}'s member/host command controllers' dispatch shape,
 * kept in this package per ADR-0014's explicit {@code chat/} feature.
 */
@Controller
class ChatController {

  private static final long RETRY_AFTER_MS = 1_000;

  private final RoomChatPort room;
  private final ChatService chatService;
  private final ChatCommandErrorSender errors;

  ChatController(RoomChatPort room, ChatService chatService, ChatCommandErrorSender errors) {
    this.room = room;
    this.chatService = chatService;
    this.errors = errors;
  }

  @MessageMapping("room.{roomId}.chat")
  void handle(
      @DestinationVariable UUID roomId,
      @Payload SendChatMessageCommand command,
      Principal principal) {
    UUID userId = userIdOf(principal);
    room.inRoomOrder(
        roomId,
        () -> execute(roomId, command, principal, userId),
        () ->
            errors.send(
                principal,
                roomId,
                command.correlationId(),
                "ROOM_UNAVAILABLE_RETRY",
                "The room is busy.",
                Map.of("retryAfterMs", RETRY_AFTER_MS)));
  }

  private void execute(
      UUID roomId, SendChatMessageCommand command, Principal principal, UUID userId) {
    try {
      dispatch(roomId, command, userId);
    } catch (ChatCommandException e) {
      errors.send(principal, roomId, command.correlationId(), e.code(), e.message());
    } catch (RuntimeException failure) {
      RoomUnavailableRetryException e = RoomUnavailableRetryException.orRethrow(failure);
      errors.send(
          principal,
          roomId,
          command.correlationId(),
          "ROOM_UNAVAILABLE_RETRY",
          e.detail(),
          Map.of("retryAfterMs", e.retryAfterMs()));
    }
  }

  private void dispatch(UUID roomId, SendChatMessageCommand command, UUID userId) {
    if (!"SEND_CHAT_MESSAGE".equals(command.type())) {
      throw new ChatCommandException(
          "UNKNOWN_COMMAND", "Unrecognised command type: " + command.type());
    }
    chatService.send(roomId, userId, command.payload());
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
