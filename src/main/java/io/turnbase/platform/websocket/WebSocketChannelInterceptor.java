package io.turnbase.platform.websocket;

import io.turnbase.platform.common.AuthenticatedUser;
import io.turnbase.platform.session.SessionService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/**
 * The single {@code clientInboundChannel} interceptor: {@code CONNECT}-frame authentication (once,
 * never re-checked per frame — {@code websocket.md} § Authentication, {@code user-accounts.md}
 * FR-SESS-010), the connection cap and reconnect lockout, Tier 6 rate limiting on every frame after
 * {@code CONNECT}, and dispatch to whichever {@link SubscriptionAuthorizer} governs a {@code
 * SUBSCRIBE} destination. Knows nothing about rooms or games — {@link SubscriptionAuthorizer} is
 * the seam for that.
 */
@Component
class WebSocketChannelInterceptor implements ChannelInterceptor {

  private static final Pattern USER_QUEUE = Pattern.compile("/user/queue/[A-Za-z0-9_-]+");

  private final SessionService sessionService;
  private final WebSocketConnectionRegistry registry;
  private final WebSocketRateLimiter rateLimiter;
  private final WebSocketRateLimitProperties properties;
  private final WebSocketFrameSizeGuard frameSizeGuard;
  private final List<SubscriptionAuthorizer> subscriptionAuthorizers;
  private final SimpMessagingTemplate messagingTemplate;

  WebSocketChannelInterceptor(
      SessionService sessionService,
      WebSocketConnectionRegistry registry,
      WebSocketRateLimiter rateLimiter,
      WebSocketRateLimitProperties properties,
      WebSocketFrameSizeGuard frameSizeGuard,
      List<SubscriptionAuthorizer> subscriptionAuthorizers,
      SimpMessagingTemplate messagingTemplate) {
    this.sessionService = sessionService;
    this.registry = registry;
    this.rateLimiter = rateLimiter;
    this.properties = properties;
    this.frameSizeGuard = frameSizeGuard;
    this.subscriptionAuthorizers = subscriptionAuthorizers;
    this.messagingTemplate = messagingTemplate;
  }

  @Override
  public @Nullable Message<?> preSend(Message<?> message, MessageChannel channel) {
    StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
    StompCommand command = accessor.getCommand();
    if (command == StompCommand.CONNECT) {
      return handleConnect(message, accessor);
    }
    if (command == StompCommand.DISCONNECT) {
      registry.unregister(requireSessionId(accessor));
      return message;
    }

    AuthenticatedUser user = principalOf(accessor);
    String stompSessionId = requireSessionId(accessor);

    // input-validation.md's pipeline: Size precedes Authorize (Tier 6 is part of that step) —
    // both are cheap, classified from headers/raw payload length alone, before any deserialization.
    WebSocketFrameSizeGuard.Violation sizeViolation =
        frameSizeGuard.check(command, accessor.getDestination(), payloadLength(message));
    if (sizeViolation != null) {
      sendError(
          user,
          stompSessionId,
          sizeViolation.code(),
          "Frame exceeds the " + sizeViolation.limitBytes() + "-byte limit for this destination.",
          Map.of());
      return null;
    }

    // Tier 6 next — cheap, classified from headers alone — before any per-destination
    // authorization that might do real work (room's subscribe-time ownership re-verification
    // retries against Redis). rate-limiting.md's own cost rationale is exactly this ordering.
    WebSocketRateLimiter.FrameDecision decision =
        rateLimiter.checkFrame(user, stompSessionId, command, accessor.getDestination());
    Message<?> rateLimited =
        switch (decision) {
          case WebSocketRateLimiter.FrameDecision.Allow ignored -> null;
          case WebSocketRateLimiter.FrameDecision.Drop drop -> {
            if (drop.shouldNotify()) {
              sendError(
                  user,
                  stompSessionId,
                  "RATE_LIMIT_EXCEEDED",
                  "You are sending messages too quickly.",
                  Map.of("bucket", drop.bucket(), "retryAfterMs", drop.retryAfterMs()));
            }
            yield DROPPED;
          }
          case WebSocketRateLimiter.FrameDecision.ForceClose forceClose -> {
            registry.closeSession(
                stompSessionId,
                forceClose.code(),
                "Too many rate-limit violations on this connection.");
            yield DROPPED;
          }
        };
    if (rateLimited != null) {
      return null;
    }

    if (command == StompCommand.SEND && !isApplicationDestination(accessor.getDestination())) {
      // Defense-in-depth (SEC-S-03): the only legitimate client SEND target is /app/*; a frame
      // aimed straight at a broker destination would bypass every @MessageMapping authorization.
      sendError(
          user,
          stompSessionId,
          "DESTINATION_NOT_ALLOWED",
          "Messages may only be sent to application destinations.",
          Map.of());
      return null;
    }
    if (command == StompCommand.SUBSCRIBE) {
      Message<?> dropped = enforceSubscriptionAuthorization(user, stompSessionId, accessor);
      if (dropped != null) {
        return null;
      }
    }
    return message;
  }

  private @Nullable Message<?> handleConnect(Message<?> message, StompHeaderAccessor accessor) {
    String stompSessionId = requireSessionId(accessor);
    Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
    Object token =
        sessionAttributes == null
            ? null
            : sessionAttributes.get(SessionCookieHandshakeInterceptor.SESSION_TOKEN_ATTRIBUTE);
    if (!(token instanceof String tokenString)) {
      throw new WebSocketAuthenticationException("Authentication is required for this connection.");
    }

    SessionService.Resolution resolution = sessionService.resolve(tokenString);
    if (!(resolution instanceof SessionService.Resolution.Valid valid)) {
      throw new WebSocketAuthenticationException("Your session is no longer valid.");
    }
    AuthenticatedUser user = valid.user();

    if (rateLimiter.isLockedOut(user.userId())) {
      throw new WebSocketAuthenticationException(
          "Too many rate-limit violations. Please try again later.");
    }
    int connectionCap =
        rateLimiter.connectionCapEnforced()
            ? properties.maxConnectionsPerUser()
            : Integer.MAX_VALUE;
    if (!registry.tryRegister(stompSessionId, user, connectionCap)) {
      throw new WebSocketAuthenticationException(
          "Too many concurrent connections for this account.");
    }

    accessor.setUser(user);
    accessor.setLeaveMutable(true);
    return MessageBuilder.createMessage(message.getPayload(), accessor.getMessageHeaders());
  }

  /** Returns a non-null sentinel when the subscription was rejected and must be dropped. */
  private @Nullable Message<?> enforceSubscriptionAuthorization(
      AuthenticatedUser user, String stompSessionId, StompHeaderAccessor accessor) {
    String destination = accessor.getDestination();
    if (destination == null) {
      return null;
    }
    if (isWildcard(destination)) {
      // AUD-02: the simple broker matches a subscription destination as an AntPathMatcher
      // pattern, so a wildcard or ancestor would widen to other users' queues and topics.
      return rejectDestination(user, stompSessionId);
    }
    if (USER_QUEUE.matcher(destination).matches()) {
      // /user/queue/x is resolved by Spring to /queue/x-user{this session}: bound to the principal.
      return null;
    }
    for (SubscriptionAuthorizer authorizer : subscriptionAuthorizers) {
      if (!authorizer.supports(destination)) {
        continue;
      }
      SubscriptionDecision decision = authorizer.authorize(user, destination, stompSessionId);
      return switch (decision) {
        case SubscriptionDecision.Allow ignored -> null;
        case SubscriptionDecision.SilentlyDrop ignored -> DROPPED;
        case SubscriptionDecision.RejectWithError reject -> {
          Map<String, Object> extra = new HashMap<>(Map.of("retryAfterMs", reject.retryAfterMs()));
          if (reject.instance() != null) {
            extra.put("instance", reject.instance());
          }
          sendError(user, stompSessionId, reject.code(), reject.message(), extra);
          yield DROPPED;
        }
      };
    }
    // No authorizer governs it — notably a raw /queue/…-user{sessionId} address, which the broker
    // would serve to anyone. Subscriptions are allow-listed, not deny-listed (AUD-02).
    return rejectDestination(user, stompSessionId);
  }

  private @Nullable Message<?> rejectDestination(AuthenticatedUser user, String stompSessionId) {
    sendError(
        user,
        stompSessionId,
        "DESTINATION_NOT_ALLOWED",
        "You cannot subscribe to this destination.",
        Map.of());
    return DROPPED;
  }

  private static boolean isWildcard(String destination) {
    return destination.indexOf('*') >= 0
        || destination.indexOf('?') >= 0
        || destination.indexOf('{') >= 0;
  }

  private static boolean isApplicationDestination(@Nullable String destination) {
    return destination != null && destination.startsWith("/app/");
  }

  private void sendError(
      AuthenticatedUser user,
      String stompSessionId,
      String code,
      String message,
      Map<String, Object> extra) {
    SimpMessageHeaderAccessor headerAccessor = SimpMessageHeaderAccessor.create();
    headerAccessor.setSessionId(stompSessionId);
    headerAccessor.setLeaveMutable(true);
    Map<String, Object> payload = new HashMap<>(Map.of("code", code, "message", message));
    payload.putAll(extra);
    messagingTemplate.convertAndSendToUser(
        user.getName(),
        "/queue/errors",
        Map.of("type", "ERROR", "payload", payload),
        headerAccessor.getMessageHeaders());
  }

  private static AuthenticatedUser principalOf(StompHeaderAccessor accessor) {
    if (accessor.getUser() instanceof AuthenticatedUser user) {
      return user;
    }
    throw new IllegalStateException(
        "a non-CONNECT frame reached the interceptor with no principal set — CONNECT must have"
            + " been rejected");
  }

  /**
   * {@code input-validation.md}: the frame's byte length, before any {@code @Payload} conversion —
   * the raw STOMP frame body has not yet been parsed at this point in the channel.
   */
  private static int payloadLength(Message<?> message) {
    return message.getPayload() instanceof byte[] bytes ? bytes.length : 0;
  }

  private static String requireSessionId(StompHeaderAccessor accessor) {
    String sessionId = accessor.getSessionId();
    if (sessionId == null) {
      throw new IllegalStateException("a STOMP frame carries no session id");
    }
    return sessionId;
  }

  /** A non-null sentinel meaning "drop this message" — the caller returns {@code null} itself. */
  private static final Message<?> DROPPED = MessageBuilder.withPayload(new byte[0]).build();
}
