package io.turnbase.platform.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.turnbase.grpc.gamehost.v1.ActionInput;
import io.turnbase.grpc.gamehost.v1.GameHostServiceGrpc;
import io.turnbase.grpc.gamehost.v1.ProcessInputRequest;
import io.turnbase.grpc.gamehost.v1.ProcessInputResponse;
import io.turnbase.grpc.gamehost.v1.ProcessResult;
import io.turnbase.grpc.gamehost.v1.ProcessStatus;
import io.turnbase.platform.PostgresIntegrationTest;
import io.turnbase.platform.SharedApplication;
import io.turnbase.platform.UsesSharedApplication;
import io.turnbase.platform.game.GameInputService;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@code IMP-M9-05} (CA-05): a confirmed leave reaches the engine right after its transaction
 * commits, with no sweep tick; a failed inline attempt is recorded and left to the sweep.
 *
 * <p>Requirements protected: {@code game-rooms.md} FR-LIFE-004; {@code reconnection-flow.md}
 * FR-DC-005, FR-EXPIRY-002.
 */
@UsesSharedApplication
class InlineLeaveDispatchIT extends PostgresIntegrationTest {

  private static final List<ProcessInputRequest> RECEIVED = new CopyOnWriteArrayList<>();
  private static final Map<String, Long> LAST_APPLIED = new ConcurrentHashMap<>();
  private static volatile boolean hostHealthy = true;

  /** While set, the fake host answers this session only once the latch opens: a hung game. */
  private static volatile @Nullable UUID hungSession;

  private static volatile CountDownLatch release = new CountDownLatch(0);

  private static ConfigurableApplicationContext context;
  private static Server fakeHost;
  private static JdbcClient jdbc;

  @BeforeAll
  static void boot() throws IOException {
    fakeHost =
        NettyServerBuilder.forPort(0)
            .addService(
                new GameHostServiceGrpc.GameHostServiceImplBase() {
                  @Override
                  public void processInput(
                      ProcessInputRequest request, StreamObserver<ProcessInputResponse> out) {
                    if (!hostHealthy) {
                      out.onError(Status.UNAVAILABLE.asRuntimeException());
                      return;
                    }
                    // As the Game Host answers: what a later input overtook was never applied.
                    Long last = LAST_APPLIED.get(request.getSessionId());
                    if (last != null && request.getSequence() < last) {
                      out.onError(Status.OUT_OF_RANGE.asRuntimeException());
                      return;
                    }
                    LAST_APPLIED.put(request.getSessionId(), request.getSequence());
                    RECEIVED.add(request);
                    if (request.getSessionId().equals(String.valueOf(hungSession))) {
                      awaitRelease();
                    }
                    out.onNext(
                        ProcessInputResponse.newBuilder()
                            .setResult(
                                ProcessResult.newBuilder()
                                    .setStatus(ProcessStatus.PROCESS_STATUS_OK))
                            .build());
                    out.onCompleted();
                  }
                })
            .build()
            .start();
    context =
        SharedApplication.run(
            "--server.port=0",
            "--management.server.port=0",
            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
            "--spring.datasource.username=" + POSTGRES.getUsername(),
            "--spring.datasource.password=" + POSTGRES.getPassword(),
            "--turnbase.artifact-store.endpoint=" + OBJECT_STORE.getS3URL(),
            "--turnbase.artifact-store.bucket=" + ARTIFACT_BUCKET,
            "--turnbase.artifact-store.access-key=" + OBJECT_STORE.getUserName(),
            "--turnbase.artifact-store.secret-key=" + OBJECT_STORE.getPassword(),
            "--turnbase.admin.username=admin",
            "--turnbase.admin.password=admin",
            "--spring.data.redis.url=" + redisUrl(),
            "--turnbase.room.lease.renew-interval=1h",
            // Any delivery in these tests must come from the inline attempt, not the sweep tick.
            "--turnbase.jobs.deadline-sweep.interval=1h");
    jdbc = context.getBean(JdbcClient.class);
    // HostRegistry is package-private to the game module; its keys are the registered shape.
    StringRedisTemplate redis = context.getBean(StringRedisTemplate.class);
    redis.opsForSet().add("hosts", "leave-host");
    redis.opsForHash().put("host:leave-host", "address", "127.0.0.1:" + fakeHost.getPort());
  }

  private static void awaitRelease() {
    try {
      boolean unused = release.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @AfterEach
  void letTheHungGameGo() {
    release.countDown();
  }

  @AfterAll
  static void shutdown() {
    fakeHost.shutdownNow();
  }

  @BeforeEach
  void reset() {
    RECEIVED.clear();
    hostHealthy = true;
    hungSession = null;
    release = new CountDownLatch(1);
  }

  /**
   * {@code room-lifecycle.md} §4, <em>The gRPC call is never inside the transaction</em>: a game
   * that never answers must cost the leaver nothing and must not hold a database connection, or a
   * handful of hostile rooms takes the pool away from every other room.
   */
  @Test
  void leavingAHungGameReturnsAtOnceAndHoldsNoDatabaseConnection() {
    Fixture hung = fixture();
    hungSession = hung.sessionId;
    HikariPoolMXBean pool =
        Objects.requireNonNull(context.getBean(HikariDataSource.class).getHikariPoolMXBean());

    Assertions.assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> context.getBean(RoomService.class).leave(hung.leaver, hung.roomId));

    await().until(() -> RECEIVED.size() == 1);
    await().during(Duration.ofMillis(300)).until(() -> pool.getActiveConnections() == 0);
    assertThat(outboxRow(hung.sessionId).get("dispatched_at")).isNull();

    release.countDown();
    await().until(() -> outboxRow(hung.sessionId).get("dispatched_at") != null);
  }

  /** The sweep serves every room, so one hung game must not hold it up, nor be sent twice. */
  @Test
  void aHungGameDelaysNeitherTheSweepNorAnotherRoomsNotification() {
    hostHealthy = false;
    Fixture hung = fixture();
    Fixture other = fixture();
    context.getBean(RoomService.class).leave(hung.leaver, hung.roomId);
    context.getBean(RoomService.class).leave(other.leaver, other.roomId);
    await().until(() -> attempts(hung) == 1 && attempts(other) == 1);
    hostHealthy = true;
    hungSession = hung.sessionId;
    GraceDeadlineSweepJob sweep = context.getBean(GraceDeadlineSweepJob.class);

    Assertions.assertTimeoutPreemptively(Duration.ofSeconds(5), sweep::run);
    await().until(() -> outboxRow(other.sessionId).get("dispatched_at") != null);
    await().until(() -> receivedFor(hung) == 1);
    Assertions.assertTimeoutPreemptively(Duration.ofSeconds(5), sweep::run);

    assertThat(outboxRow(hung.sessionId).get("dispatched_at")).isNull();
    assertThat(receivedFor(hung)).isEqualTo(1);
  }

  private static long attempts(Fixture f) {
    return number(outboxRow(f.sessionId), "attempts");
  }

  private static long receivedFor(Fixture f) {
    return RECEIVED.stream().filter(r -> r.getSessionId().equals(f.sessionId.toString())).count();
  }

  @Test
  void anExplicitLeaveReachesTheEngineWithoutWaitingForASweepTick() {
    Fixture f = fixture();

    context.getBean(RoomService.class).leave(f.leaver, f.roomId);

    await().until(() -> outboxRow(f.sessionId).get("dispatched_at") != null);
    assertThat(RECEIVED).hasSize(1);
    assertThat(RECEIVED.get(0).getSessionId()).isEqualTo(f.sessionId.toString());
    assertThat(RECEIVED.get(0).getPlayerLeft().getPlayer().getPlayerId())
        .isEqualTo(f.leaver.toString());
    Map<String, Object> row = outboxRow(f.sessionId);
    assertThat(row.get("dispatched_at")).isNotNull();
    assertThat(row.get("sequence")).isNotNull();
  }

  @Test
  void aFailedInlineAttemptIsRecordedAndTheSweepRetriesTheSameSequence() {
    hostHealthy = false;
    Fixture f = fixture();

    context.getBean(RoomService.class).leave(f.leaver, f.roomId);

    await().until(() -> attempts(f) == 1);
    Map<String, Object> failed = outboxRow(f.sessionId);
    assertThat(failed.get("dispatched_at")).isNull();
    assertThat(number(failed, "attempts")).isEqualTo(1);
    assertThat(failed.get("last_error")).isNotNull();
    assertThat(RECEIVED).isEmpty();

    hostHealthy = true;
    context.getBean(GraceDeadlineSweepJob.class).run();

    await().until(() -> outboxRow(f.sessionId).get("dispatched_at") != null);
    assertThat(RECEIVED).hasSize(1);
    assertThat(RECEIVED.get(0).getSequence()).isEqualTo(number(failed, "sequence"));
    assertThat(outboxRow(f.sessionId).get("dispatched_at")).isNotNull();
  }

  /** The game must learn that the player left, although a move got through first (IMP-M22-11). */
  @Test
  void aLeaveThatAMoveOvertookReachesTheGameExactlyOnce() {
    hostHealthy = false;
    Fixture f = fixture();
    context.getBean(RoomService.class).leave(f.leaver, f.roomId);
    await().until(() -> attempts(f) == 1);

    hostHealthy = true;
    GameInputService.Result move =
        context
            .getBean(GameInputService.class)
            .submitAction(f.sessionId, ActionInput.getDefaultInstance());
    assertThat(move.outcome()).isEqualTo(GameInputService.Outcome.DELIVERED);
    context.getBean(GraceDeadlineSweepJob.class).run();
    await().until(() -> outboxRow(f.sessionId).get("dispatched_at") != null);
    context.getBean(GraceDeadlineSweepJob.class).run();

    assertThat(RECEIVED).filteredOn(ProcessInputRequest::hasPlayerLeft).hasSize(1);
    assertThat(RECEIVED).filteredOn(ProcessInputRequest::hasAction).hasSize(1);
    assertThat(RECEIVED.getLast().getSequence())
        .isEqualTo(number(outboxRow(f.sessionId), "sequence"));
  }

  /** The other way round: the move takes its number first and the leave arrives before it. */
  @Test
  void aMoveThatALeaveOvertookIsSentAgainUnderANewSequence() {
    Fixture f = fixture();
    LAST_APPLIED.put(f.sessionId.toString(), 2L);

    GameInputService.Result move =
        context
            .getBean(GameInputService.class)
            .submitAction(f.sessionId, ActionInput.getDefaultInstance());

    assertThat(move.outcome()).isEqualTo(GameInputService.Outcome.DELIVERED);
    assertThat(RECEIVED).hasSize(1);
  }

  private static long number(Map<String, Object> row, String column) {
    return ((Number) Objects.requireNonNull(row.get(column))).longValue();
  }

  private record Fixture(UUID roomId, UUID sessionId, UUID leaver) {}

  private static Fixture fixture() {
    UUID gameId = UUID.randomUUID();
    UUID roomId = UUID.randomUUID();
    UUID sessionId = UUID.randomUUID();
    jdbc.sql(
            "INSERT INTO game (game_id, title, short_description, badge, owner_user_id)"
                + " VALUES (:gameId, 'Test Game', 'A game for testing.', 'OFFICIAL', NULL)")
        .param("gameId", gameId)
        .update();
    jdbc.sql(
            "INSERT INTO room (room_id, game_id, game_version, visibility, state,"
                + " active_session_id) VALUES (:roomId, :gameId, '1.0.0', 'PUBLIC',"
                + " 'IN_PROGRESS', :sessionId)")
        .param("roomId", roomId)
        .param("gameId", gameId)
        .param("sessionId", sessionId)
        .update();
    StringRedisTemplate redis = context.getBean(StringRedisTemplate.class);
    redis.opsForValue().set("routing:" + sessionId, "leave-host");
    redis.opsForValue().set("seq:" + sessionId, "0");
    redis.opsForValue().set("delivered:" + sessionId, "0");
    redis.opsForValue().set("failcount:" + sessionId, "0");
    context.getBean(RoomOwnershipService.class).claim(roomId);
    UUID host = participant(roomId, 1);
    UUID leaver = participant(roomId, 2);
    jdbc.sql("update room set host_user_id = :host where room_id = :roomId")
        .param("host", host)
        .param("roomId", roomId)
        .update();
    return new Fixture(roomId, sessionId, leaver);
  }

  private static UUID participant(UUID roomId, long joinOrder) {
    UUID userId = UUID.randomUUID();
    String username = "user" + joinOrder + "-" + userId.toString().substring(0, 8);
    jdbc.sql(
            "insert into app_user (user_id, kind, username, username_skeleton, guest_serial)"
                + " values (:userId, 'GUEST', :username, :username, :serial)")
        .param("userId", userId)
        .param("username", username)
        .param("serial", userId.getLeastSignificantBits() & Long.MAX_VALUE)
        .update();
    jdbc.sql(
            "insert into room_participant (room_id, user_id, role, join_order, connection_count)"
                + " values (:roomId, :userId, 'PLAYER', :joinOrder, 1)")
        .param("roomId", roomId)
        .param("userId", userId)
        .param("joinOrder", joinOrder)
        .update();
    return userId;
  }

  private static Map<String, Object> outboxRow(UUID sessionId) {
    return jdbc.sql("select * from game_input_outbox where session_id = :sessionId")
        .param("sessionId", sessionId)
        .query()
        .singleRow();
  }
}
