package io.turnbase.platform.room;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.turnbase.grpc.gamehost.v1.ActionInput;
import io.turnbase.platform.common.AuthenticatedUser;
import io.turnbase.platform.game.GameInputService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import tools.jackson.databind.json.JsonMapper;

class GameActionControllerTest {

  private final JsonMapper mapper = JsonMapper.builder().build();
  private final RoomOutboxRepository repository = mock(RoomOutboxRepository.class);
  private final GameInputService inputs = mock(GameInputService.class);
  private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
  private final ParticipantCache participants =
      new ParticipantCache(mock(RoomOwnershipService.class));
  private final GameCallLanes lanes = mock(GameCallLanes.class);
  private final GameActionController controller =
      new GameActionController(repository, participants, inputs, messaging, mapper, lanes);

  private final UUID sessionId = UUID.randomUUID();
  private final UUID userId = UUID.randomUUID();
  private final UUID teamId = UUID.randomUUID();
  private final AuthenticatedUser principal = mock(AuthenticatedUser.class);

  @BeforeEach
  void callsRunAtOnce() {
    when(lanes.submit(eq(GameCallLanes.Kind.ACTION), eq(sessionId), any()))
        .thenAnswer(
            call -> {
              call.<Runnable>getArgument(2).run();
              return true;
            });
  }

  private RoomCommandEnvelope action(String json) throws Exception {
    return new RoomCommandEnvelope("SUBMIT_ACTION", "c-1", mapper.readTree(json));
  }

  @SuppressWarnings("unchecked")
  private String errorCode() {
    ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
    verify(messaging).convertAndSendToUser(any(), eq("/queue/errors"), sent.capture());
    Map<String, Object> envelope = (Map<String, Object>) sent.getValue();
    Map<String, Object> payload = (Map<String, Object>) envelope.get("payload");
    assertThat(payload).containsEntry("correlationId", "c-1");
    return String.valueOf(requireNonNull(payload).get("code"));
  }

  @Test
  void attachesTheServerSideIdentityAndIgnoresAClaimedOne() throws Exception {
    when(principal.userId()).thenReturn(userId);
    stubActor("PLAYER", teamId, "bob");
    when(inputs.submitAction(eq(sessionId), any()))
        .thenReturn(new GameInputService.Result(GameInputService.Outcome.DELIVERED, null));

    controller.handle(sessionId, action("{\"move\":\"e4\",\"playerId\":\"mallory\"}"), principal);

    ArgumentCaptor<ActionInput> sent = ArgumentCaptor.forClass(ActionInput.class);
    verify(inputs).submitAction(eq(sessionId), sent.capture());
    assertThat(sent.getValue().getPlayer().getPlayerId()).isEqualTo(userId.toString());
    assertThat(sent.getValue().getPlayer().getDisplayName()).isEqualTo("bob");
    assertThat(sent.getValue().getPlayer().getTeamId()).isEqualTo(teamId.toString());
    assertThat(sent.getValue().getPayload().toStringUtf8()).contains("\"move\":\"e4\"");
  }

  @Test
  void nonParticipantOrInactiveSessionIsNotMember() throws Exception {
    when(principal.userId()).thenReturn(userId);
    when(repository.sessionRoomView(sessionId)).thenReturn(Optional.empty());

    controller.handle(sessionId, action("{}"), principal);

    assertThat(errorCode()).isEqualTo("NOT_MEMBER");
    verify(inputs, never()).submitAction(any(), any());
  }

  @Test
  void spectatorIsRoleNotEligible() throws Exception {
    when(principal.userId()).thenReturn(userId);
    stubActor("SPECTATOR", null, "erin");

    controller.handle(sessionId, action("{}"), principal);

    assertThat(errorCode()).isEqualTo("ROLE_NOT_ELIGIBLE");
    verify(inputs, never()).submitAction(any(), any());
  }

  @Test
  void aGameFailureIsToldToTheActingPlayerAsItsKindOnly() throws Exception {
    when(principal.userId()).thenReturn(userId);
    when(principal.getName()).thenReturn(userId.toString());
    stubActor("PLAYER", teamId, "bob");
    when(inputs.submitAction(eq(sessionId), any()))
        .thenReturn(
            new GameInputService.Result(GameInputService.Outcome.REJECTED, "HANDLER_EXCEPTION"));

    controller.handle(sessionId, action("{}"), principal);

    ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
    verify(messaging)
        .convertAndSendToUser(eq(userId.toString()), eq("/queue/errors"), sent.capture());
    @SuppressWarnings("unchecked")
    Map<String, Object> payload =
        (Map<String, Object>) ((Map<String, Object>) sent.getValue()).get("payload");
    assertThat(payload)
        .containsEntry("code", "ACTION_REJECTED")
        .containsEntry("kind", "HANDLER_EXCEPTION")
        .containsEntry("correlationId", "c-1")
        .doesNotContainKey("message");
  }

  @Test
  void anInfrastructureFailureDropsTheActionAsUnavailable() throws Exception {
    when(principal.userId()).thenReturn(userId);
    stubActor("PLAYER", teamId, "bob");
    when(inputs.submitAction(eq(sessionId), any()))
        .thenReturn(new GameInputService.Result(GameInputService.Outcome.RETRY, null));

    controller.handle(sessionId, action("{}"), principal);

    ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
    verify(messaging).convertAndSendToUser(any(), eq("/queue/errors"), sent.capture());
    assertThat(sent.getValue().toString()).contains("ACTION_REJECTED", "kind=UNAVAILABLE");
  }

  @Test
  void anActionThatFailsBecauseRedisIsAwayIsRefusedAsUnavailable() throws Exception {
    when(principal.userId()).thenReturn(userId);
    stubActor("PLAYER", teamId, "bob");
    when(inputs.submitAction(eq(sessionId), any()))
        .thenThrow(new RedisConnectionFailureException("refused"));

    controller.handle(sessionId, action("{}"), principal);

    ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
    verify(messaging).convertAndSendToUser(any(), eq("/queue/errors"), sent.capture());
    assertThat(sent.getValue().toString()).contains("ACTION_REJECTED", "kind=UNAVAILABLE");
  }

  @Test
  void anActionIsRefusedAsUnavailableWhenPostgresCannotSayWhoActs() throws Exception {
    when(principal.userId()).thenReturn(userId);
    when(repository.sessionRoomView(sessionId))
        .thenThrow(new QueryTimeoutException("PostgreSQL is away"));

    controller.handle(sessionId, action("{}"), principal);

    ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
    verify(messaging).convertAndSendToUser(any(), eq("/queue/errors"), sent.capture());
    assertThat(sent.getValue().toString()).contains("ACTION_REJECTED", "kind=UNAVAILABLE");
    verify(inputs, never()).submitAction(any(), any());
  }

  @Test
  void anActionTheLaneHasNoPlaceForIsRefusedAsBusyAndNeverReachesTheGame() throws Exception {
    when(principal.userId()).thenReturn(userId);
    stubActor("PLAYER", teamId, "bob");
    when(lanes.submit(eq(GameCallLanes.Kind.ACTION), eq(sessionId), any())).thenReturn(false);

    controller.handle(sessionId, action("{}"), principal);

    ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
    verify(messaging).convertAndSendToUser(any(), eq("/queue/errors"), sent.capture());
    assertThat(sent.getValue().toString())
        .contains("ACTION_REJECTED", "kind=BUSY", "correlationId=c-1");
    verify(inputs, never()).submitAction(any(), any());
  }

  private void stubActor(String role, @Nullable UUID team, String username) {
    when(repository.sessionRoomView(sessionId))
        .thenReturn(
            Optional.of(
                new SessionRoomView(
                    UUID.randomUUID(),
                    sessionId,
                    "IN_PROGRESS",
                    List.of(new SessionRoomView.Member(userId, role, team, username)))));
  }
}
