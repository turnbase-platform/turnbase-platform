package io.turnbase.platform.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.ByteString;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.turnbase.grpc.gamehost.v1.BroadcastEffect;
import io.turnbase.grpc.gamehost.v1.CreateSessionRequest;
import io.turnbase.grpc.gamehost.v1.CreateSessionResponse;
import io.turnbase.grpc.gamehost.v1.Effect;
import io.turnbase.grpc.gamehost.v1.GameHostRegistryServiceGrpc;
import io.turnbase.grpc.gamehost.v1.GameHostServiceGrpc;
import io.turnbase.grpc.gamehost.v1.ProcessInputRequest;
import io.turnbase.grpc.gamehost.v1.ProcessInputResponse;
import io.turnbase.grpc.gamehost.v1.ProcessResult;
import io.turnbase.grpc.gamehost.v1.ProcessStatus;
import io.turnbase.grpc.gamehost.v1.RegisterRequest;
import io.turnbase.grpc.gamehost.v1.ResyncRequest;
import io.turnbase.grpc.gamehost.v1.ResyncResponse;
import io.turnbase.platform.PostgresIntegrationTest;
import io.turnbase.platform.SharedApplication;
import io.turnbase.platform.UsesSharedApplication;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code IMP-M22-09}, {@code IMP-M22-10} / {@code game-sandbox.md} §6 *Slow rooms*: games that
 * never answer must not hold the threads that read other players' sockets.
 *
 * <p>Those threads are the inbound channel's pool and, once it is full, the Tomcat worker that read
 * the frame (the pool's caller-runs policy). A flood therefore has to fill both; the worker pool is
 * made small here so that a handful of connections can do it instead of two hundred.
 */
@UsesSharedApplication
class HangingGamesIT extends PostgresIntegrationTest {

  private static final int INBOUND_THREADS = 4 * Runtime.getRuntime().availableProcessors();
  private static final int TOMCAT_WORKERS = 8;

  /** The rate limiter's own bursts ({@code rate-limiting.md} Tier 6), left at their defaults. */
  private static final int ACTION_BURST = 10;

  private static final int SYNC_BURST = 2;
  private static final int COMMAND_BURST = 9; // 10, and START_GAME took one
  private static final int CHAT_BURST = 5;

  private final JsonMapper objectMapper = JsonMapper.builder().build();
  private final RestTemplate restTemplate = new RestTemplate(new JdkClientHttpRequestFactory());
  private final FakeHost host = new FakeHost();
  private final List<StompSession> connections = new ArrayList<>();

  private @Nullable ConfigurableApplicationContext context;
  private @Nullable Server hostServer;
  private String baseUrl = "";
  private String wsUrl = "";
  private UUID gameId = UUID.randomUUID();

  @BeforeEach
  void start() throws Exception {
    ConfigurableApplicationContext booted =
        SharedApplication.run(
            "--server.port=0",
            "--server.tomcat.threads.max=" + TOMCAT_WORKERS,
            "--server.tomcat.threads.min-spare=" + TOMCAT_WORKERS,
            "--turnbase.orchestration.host-wait=0s",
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
            "--turnbase.rate-limit.minting.guest.capacity=1000000",
            "--turnbase.room.lease.renew-interval=1h",
            "--turnbase.jobs.deadline-sweep.interval=1h");
    context = booted;
    int port = Integer.parseInt(booted.getEnvironment().getProperty("local.server.port"));
    baseUrl = "http://127.0.0.1:" + port;
    wsUrl = "ws://127.0.0.1:" + port + "/ws";
    Server server = NettyServerBuilder.forPort(0).addService(host).build().start();
    hostServer = server;
    ManagedChannel registry =
        NettyChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
    try {
      GameHostRegistryServiceGrpc.newBlockingStub(registry)
          .register(
              RegisterRequest.newBuilder()
                  .setInstanceId("fake-host-" + UUID.randomUUID())
                  .setAddress("127.0.0.1:" + server.getPort())
                  .addRuntimeTypes("jvm")
                  .build());
    } finally {
      registry.shutdownNow();
    }
    gameId = seedGame();
  }

  @AfterEach
  void stop() throws InterruptedException {
    host.release.countDown();
    // What the released calls still write must not meet the next test's emptying of the stores.
    GameCallLanes lanes = context().getBean(GameCallLanes.class);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (lanes.active() > 0 && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    connections.forEach(
        c -> {
          if (c.isConnected()) {
            c.disconnect();
          }
        });
    if (hostServer != null) {
      hostServer.shutdown();
    }
  }

  @Test
  void actionsAndResyncsStuckInHangingGamesDelayNobodyElse() throws Exception {
    Player honest = startedRoom();
    assertAnsweredWithinOneSecond(honest); // nobody is attacking yet
    int perRoom = ACTION_BURST + SYNC_BURST;
    List<Player> attackers = new ArrayList<>();
    for (int i = 0; i < INBOUND_THREADS / perRoom + 1 + TOMCAT_WORKERS; i++) {
      attackers.add(startedRoom());
    }
    attackers.forEach(a -> host.hanging.add(a.sessionId()));

    for (Player attacker : attackers) {
      for (int i = 0; i < SYNC_BURST; i++) {
        attacker.sync("s" + i);
      }
      for (int i = 0; i < ACTION_BURST; i++) {
        attacker.act("a" + i, i);
      }
    }
    awaitHanging(attackers.size());
    Thread.sleep(500); // the rest of the flood arrives and takes what it can

    assertAnsweredWithinOneSecond(honest);
  }

  @Test
  void gamesThatHangWhileStartingDelayNobodyElse() throws Exception {
    Player honest = startedRoom();
    assertAnsweredWithinOneSecond(honest); // nobody is attacking yet
    List<Player> attackers = new ArrayList<>();
    for (int i = 0; i < INBOUND_THREADS + TOMCAT_WORKERS; i++) {
      attackers.add(lobby());
    }
    host.hangOnCreate = true;

    attackers.forEach(Player::start);
    awaitHanging(INBOUND_THREADS);
    Thread.sleep(500);

    assertAnsweredWithinOneSecond(honest);
  }

  @Test
  void commandsAndChatInRoomsStuckStartingDelayNobodyElse() throws Exception {
    Player honest = startedRoom();
    assertAnsweredWithinOneSecond(honest); // nobody is attacking yet
    int perRoom = COMMAND_BURST + CHAT_BURST;
    List<Player> attackers = new ArrayList<>();
    for (int i = 0; i < INBOUND_THREADS / perRoom + 1 + TOMCAT_WORKERS; i++) {
      attackers.add(lobby());
    }
    startAndHang(attackers);

    for (Player attacker : attackers) {
      for (int i = 0; i < CHAT_BURST; i++) {
        attacker.chat("c" + i);
      }
      for (int i = 0; i < COMMAND_BURST; i++) {
        attacker.ready("r" + i, i % 2 == 0);
      }
    }
    Thread.sleep(300); // each waits up to two seconds for its room

    assertAnsweredWithinOneSecond(honest);
  }

  @Test
  void openingRoomsStuckStartingDelaysNobodyElse() throws Exception {
    Player honest = startedRoom();
    assertAnsweredWithinOneSecond(honest); // nobody is attacking yet
    List<Player> attackers = new ArrayList<>();
    List<StompSession> tabs = new ArrayList<>();
    for (int i = 0; i < 2 * TOMCAT_WORKERS; i++) {
      Player attacker = lobby();
      attackers.add(attacker);
      tabs.add(connect(attacker.cookie()));
    }
    startAndHang(attackers);

    for (int i = 0; i < tabs.size(); i++) {
      subscribe(tabs.get(i), "/topic/room." + attackers.get(i).roomId());
    }
    Thread.sleep(300);

    assertAnsweredWithinOneSecond(honest);
  }

  @Test
  void aRoomStuckStartingRefusesWhatWaitsTooLong() throws Exception {
    Player player = lobby();
    Thread.sleep(100); // the subscriptions
    startAndHang(List.of(player));

    player.chat("hello?");

    Map<?, ?> error = payloadOf(next(player.errors(), 4_000));
    assertThat(error.get("code")).isEqualTo("ROOM_UNAVAILABLE_RETRY");
    assertThat(error.get("correlationId")).isEqualTo("chat");
    assertThat(player.chat()).isEmpty();
  }

  /** Nobody can be asked to disconnect again: however long the start takes, it is recorded. */
  @Test
  void whoeverLeavesDuringALongStartIsStillSeenLeaving() throws Exception {
    Player player = lobby();
    Thread.sleep(100); // the subscriptions
    startAndHang(List.of(player));

    player.stomp().disconnect();
    Thread.sleep(RoomEventExecutor.LOCK_TIMEOUT_MS + 500);
    host.release.countDown();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (connectionCount(player.roomId()) > 0 && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    assertThat(connectionCount(player.roomId())).isZero();
  }

  private int connectionCount(UUID roomId) {
    return context()
        .getBean(JdbcClient.class)
        .sql("select connection_count from room_participant where room_id = :roomId")
        .param("roomId", roomId)
        .query(Integer.class)
        .single();
  }

  @Test
  void whatWaitsForTheRoomRunsInTheOrderItArrived() throws Exception {
    Player player = lobby();
    Thread.sleep(100); // the subscriptions
    player.room().clear();
    CountDownLatch held = new CountDownLatch(1);
    CountDownLatch free = new CountDownLatch(1);
    RoomEventExecutor events = context().getBean(RoomEventExecutor.class);
    Thread holder =
        Thread.ofVirtual()
            .start(
                () ->
                    events.withLock(
                        player.roomId(),
                        () -> {
                          held.countDown();
                          try {
                            return free.await(10, TimeUnit.SECONDS);
                          } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                          }
                        }));
    assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();

    UUID teamId =
        context()
            .getBean(JdbcClient.class)
            .sql("select team_id from room_team where room_id = :roomId")
            .param("roomId", player.roomId())
            .query(UUID.class)
            .single();
    int sent = 8;
    for (int i = 0; i < sent; i++) {
      player.resizeTeam(teamId, 1 + i % 2);
      Thread.sleep(50); // one client's frames may overtake each other in the inbound pool
    }
    free.countDown();
    holder.join();

    List<Object> sizes = new ArrayList<>();
    List<Long> versions = new ArrayList<>();
    for (int i = 0; i < sent; i++) {
      Map<String, Object> event = next(player.room(), 5_000);
      assertThat(event.get("type")).isEqualTo("TEAM_RESIZED");
      sizes.add(payloadOf(event).get("newConfiguredSize"));
      versions.add(((Number) Objects.requireNonNull(event.get("version"))).longValue());
    }
    assertThat(sizes).containsExactly(1, 2, 1, 2, 1, 2, 1, 2);
    assertThat(versions).isSorted().doesNotHaveDuplicates();
  }

  @Test
  void oneSessionsActionsStayInOrderAndTheExcessIsRefusedAsBusy() throws Exception {
    Player player = startedRoom();
    host.hanging.add(player.sessionId());
    int sent = GameCallLanes.MAX_WAITING_ACTIONS + 4;

    player.act("a0", 0);
    awaitHanging(1);
    for (int i = 1; i < sent; i++) {
      player.act("a" + i, i);
      // One client's frames may overtake each other in the inbound pool; spaced, they do not. The
      // spacing also stays inside the rate limit (burst 10, then 5 per second).
      Thread.sleep(i < ACTION_BURST - 1 ? 50 : 210);
    }

    // One running, MAX_WAITING_ACTIONS waiting: the last three find no room.
    for (int i = sent - 3; i < sent; i++) {
      Map<?, ?> error = payloadOf(next(player.errors(), 5_000));
      assertThat(error.get("code")).isEqualTo("ACTION_REJECTED");
      assertThat(error.get("kind")).isEqualTo("BUSY");
      assertThat(error.get("correlationId")).isEqualTo("a" + i);
      assertThat(error.get("sessionId")).isEqualTo(player.sessionId());
    }
    assertThat(host.inputs).as("nothing overtakes the running call").hasSize(1);

    host.release.countDown();

    int accepted = GameCallLanes.MAX_WAITING_ACTIONS + 1;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (host.inputs.size() < accepted && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < accepted; i++) {
      expected.add("{\"n\":" + i + "}");
    }
    assertThat(host.inputs)
        .extracting(r -> r.getAction().getPayload().toStringUtf8())
        .containsExactlyElementsOf(expected);
    assertThat(host.inputs).extracting(ProcessInputRequest::getSequence).isSorted();
  }

  private void assertAnsweredWithinOneSecond(Player honest) throws Exception {
    long before = System.nanoTime();
    honest.act("move", 1);
    honest.chat("still here");
    Map<String, Object> event = honest.game().poll(1, TimeUnit.SECONDS);
    long left = TimeUnit.SECONDS.toNanos(1) - (System.nanoTime() - before);
    Map<String, Object> chat = honest.chat().poll(Math.max(left, 0), TimeUnit.NANOSECONDS);
    assertThat(event).as("the honest room's move was answered within a second").isNotNull();
    assertThat(chat).as("a chat message was delivered within a second").isNotNull();
  }

  private void startAndHang(List<Player> players) throws InterruptedException {
    host.hangOnCreate = true;
    players.forEach(Player::start);
    awaitHanging(players.size());
    assertThat(host.stuck).as("rooms held by their start").hasSize(players.size());
  }

  private void awaitHanging(int calls) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (host.stuck.size() < calls && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    // Before the change fewer calls get through than were sent: the threads run out first.
    assertThat(host.stuck).as("calls hanging in the Game Host").isNotEmpty();
  }

  // ---------------------------------------------------------------------
  // The Game Host
  // ---------------------------------------------------------------------

  /** Answers every call at once, except those of a hanging session, which wait for the release. */
  private static final class FakeHost extends GameHostServiceGrpc.GameHostServiceImplBase {

    final Set<String> hanging = ConcurrentHashMap.newKeySet();
    final List<String> stuck = new CopyOnWriteArrayList<>();
    final List<ProcessInputRequest> inputs = new CopyOnWriteArrayList<>();
    final CountDownLatch release = new CountDownLatch(1);
    volatile boolean hangOnCreate;

    private void hang(String sessionId) {
      stuck.add(sessionId);
      try {
        if (!release.await(60, TimeUnit.SECONDS)) {
          throw new IllegalStateException("never released");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void createSession(
        CreateSessionRequest request, StreamObserver<CreateSessionResponse> out) {
      if (hangOnCreate) {
        hang(request.getSessionId());
      }
      out.onNext(
          CreateSessionResponse.newBuilder()
              .setResult(
                  ProcessResult.newBuilder()
                      .setSessionId(request.getSessionId())
                      .setStatus(ProcessStatus.PROCESS_STATUS_OK))
              .build());
      out.onCompleted();
    }

    @Override
    public void processInput(
        ProcessInputRequest request, StreamObserver<ProcessInputResponse> out) {
      inputs.add(request);
      if (hanging.contains(request.getSessionId())) {
        hang(request.getSessionId());
      }
      out.onNext(
          ProcessInputResponse.newBuilder()
              .setResult(
                  ProcessResult.newBuilder()
                      .setSessionId(request.getSessionId())
                      .setSequence(request.getSequence())
                      .setStatus(ProcessStatus.PROCESS_STATUS_OK)
                      .addEffects(
                          Effect.newBuilder()
                              .setBroadcast(
                                  BroadcastEffect.newBuilder()
                                      .setPayload(ByteString.copyFromUtf8("{\"moved\":true}")))))
              .build());
      out.onCompleted();
    }

    @Override
    public void resync(ResyncRequest request, StreamObserver<ResyncResponse> out) {
      if (hanging.contains(request.getSessionId())) {
        hang(request.getSessionId());
      }
      out.onNext(
          ResyncResponse.newBuilder()
              .setSessionId(request.getSessionId())
              .setStatus(ProcessStatus.PROCESS_STATUS_OK)
              .build());
      out.onCompleted();
    }
  }

  // ---------------------------------------------------------------------
  // Players
  // ---------------------------------------------------------------------

  private record Player(
      StompSession stomp,
      String cookie,
      UUID roomId,
      String sessionId,
      BlockingQueue<Map<String, Object>> room,
      BlockingQueue<Map<String, Object>> game,
      BlockingQueue<Map<String, Object>> chat,
      BlockingQueue<Map<String, Object>> errors) {

    void start() {
      send("/app/room." + roomId + ".host", "START_GAME", "start", null);
    }

    void resizeTeam(UUID teamId, int size) {
      send(
          "/app/room." + roomId + ".host",
          "RESIZE_TEAM",
          "resize",
          Map.of("teamId", teamId, "newSize", size));
    }

    void ready(String correlationId, boolean ready) {
      send(
          "/app/room." + roomId + ".member", "TOGGLE_READY", correlationId, Map.of("ready", ready));
    }

    void act(String correlationId, int n) {
      send("/app/game." + sessionId + ".action", "SUBMIT_ACTION", correlationId, Map.of("n", n));
    }

    void sync(String correlationId) {
      send("/app/game." + sessionId + ".sync", "REQUEST_GAME_SYNC", correlationId, null);
    }

    void chat(String text) {
      send(
          "/app/room." + roomId + ".chat",
          "SEND_CHAT_MESSAGE",
          "chat",
          Map.of("channel", "ROOM", "text", text));
    }

    private void send(
        String destination, String type, String correlationId, @Nullable Object payload) {
      Map<String, Object> envelope = new HashMap<>();
      envelope.put("type", type);
      envelope.put("correlationId", correlationId);
      if (payload != null) {
        envelope.put("payload", payload);
      }
      stomp.send(destination, envelope);
    }
  }

  /** A connected host, alone in a room of the one-player game. */
  private Player lobby() throws Exception {
    String cookie = mintGuestCookie();
    UUID roomId = createRoom(cookie);
    StompSession stomp = connect(cookie);
    return new Player(
        stomp,
        cookie,
        roomId,
        "",
        subscribe(stomp, "/topic/room." + roomId),
        new LinkedBlockingQueue<>(),
        subscribe(stomp, "/topic/room." + roomId + ".chat"),
        subscribe(stomp, "/user/queue/errors"));
  }

  private StompSession connect(String cookie) throws Exception {
    WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
    client.setMessageConverter(new MappingJackson2MessageConverter());
    WebSocketHttpHeaders handshake = new WebSocketHttpHeaders();
    handshake.add(HttpHeaders.COOKIE, cookie);
    StompSession stomp =
        client
            .connectAsync(wsUrl, handshake, new StompSessionHandlerAdapter() {})
            .get(5, TimeUnit.SECONDS);
    connections.add(stomp);
    return stomp;
  }

  private Player startedRoom() throws Exception {
    Player lobby = lobby();
    Thread.sleep(100); // the subscriptions
    lobby.start();
    Map<String, Object> started = next(lobby.room(), 10_000);
    while (!"GAME_STARTED".equals(started.get("type"))) {
      started = next(lobby.room(), 10_000);
    }
    String sessionId = (String) Objects.requireNonNull(payloadOf(started).get("sessionId"));
    BlockingQueue<Map<String, Object>> game = subscribe(lobby.stomp(), "/topic/game." + sessionId);
    Thread.sleep(100);
    return new Player(
        lobby.stomp(),
        lobby.cookie(),
        lobby.roomId(),
        sessionId,
        lobby.room(),
        game,
        lobby.chat(),
        lobby.errors());
  }

  private static Map<String, Object> next(BlockingQueue<Map<String, Object>> queue, long millis)
      throws InterruptedException {
    return Objects.requireNonNull(
        queue.poll(millis, TimeUnit.MILLISECONDS), "expected a message but none arrived");
  }

  private static Map<?, ?> payloadOf(Map<String, Object> message) {
    return (Map<?, ?>) Objects.requireNonNull(message.get("payload"));
  }

  private static BlockingQueue<Map<String, Object>> subscribe(
      StompSession session, String destination) {
    BlockingQueue<Map<String, Object>> sink = new LinkedBlockingQueue<>();
    session.subscribe(
        destination,
        new StompFrameHandler() {
          @Override
          public Type getPayloadType(StompHeaders headers) {
            return Map.class;
          }

          @Override
          @SuppressWarnings("unchecked")
          public void handleFrame(StompHeaders headers, @Nullable Object payload) {
            sink.add((Map<String, Object>) Objects.requireNonNull(payload));
          }
        });
    return sink;
  }

  private UUID createRoom(String cookie) throws IOException {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.add(HttpHeaders.COOKIE, cookie);
    ResponseEntity<String> response =
        restTemplate.exchange(
            baseUrl + "/api/rooms",
            HttpMethod.POST,
            new HttpEntity<>(
                "{\"gameId\":\"%s\",\"visibility\":\"PUBLIC\",\"spectatingEnabled\":true}"
                    .formatted(gameId),
                headers),
            String.class);
    return UUID.fromString(
        objectMapper
            .readTree(Objects.requireNonNull(response.getBody()))
            .path("roomId")
            .asString());
  }

  private String mintGuestCookie() {
    ResponseEntity<String> response =
        restTemplate.exchange(
            baseUrl + "/api/auth/guest", HttpMethod.POST, HttpEntity.EMPTY, String.class);
    return Objects.requireNonNull(response.getHeaders().get(HttpHeaders.SET_COOKIE)).stream()
        .filter(c -> c.startsWith("turnbase_session="))
        .findFirst()
        .orElseThrow()
        .split(";", 2)[0];
  }

  private ConfigurableApplicationContext context() {
    return Objects.requireNonNull(context);
  }

  /** A game one player can start alone. */
  private UUID seedGame() {
    JdbcClient jdbc = context().getBean(JdbcClient.class);
    UUID id = UUID.randomUUID();
    UUID versionId = UUID.randomUUID();
    jdbc.sql(
            "insert into game (game_id, title, short_description, badge, listed)"
                + " values (:gameId, 'Test Game', 'A game for tests', 'OFFICIAL', true)")
        .param("gameId", id)
        .update();
    jdbc.sql(
            """
            insert into game_version (version_id, game_id, version, status, manifest,
                declared_size_bytes, upload_expires_at, min_players, max_players,
                supports_ai, supports_spectators, supports_mid_game_join, activated_at)
            values (:versionId, :gameId, '1.0.0', 'ACTIVE', :manifest::jsonb,
                1024, now(), 1, 2, false, true, true, now())
            """)
        .param("versionId", versionId)
        .param("gameId", id)
        .param(
            "manifest",
            """
            {"backend":{"entryPoint":"com.acme.Game"},"frontend":{"entryPoint":"main.js"},
            "teamTemplates":[
              {"name":"All","size":{"min":1,"max":2},"count":{"min":1,"max":1}}
            ],
            "parameters":[]}
            """)
        .update();
    jdbc.sql("update game set active_version_id = :versionId where game_id = :gameId")
        .param("versionId", versionId)
        .param("gameId", id)
        .update();
    return id;
  }
}
