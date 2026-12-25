package io.turnbase.platform.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.turnbase.grpc.gamehost.v1.GameHostServiceGrpc;
import io.turnbase.grpc.gamehost.v1.ResyncRequest;
import io.turnbase.platform.common.GrpcCorrelationClientInterceptor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * {@code IMP-M16-10}: the gRPC client threads are bounded and released (load-testing finding 5:
 * four {@code grpc-default-worker} threads that never went away).
 */
class GameHostChannelsTest {

  @Test
  void callExecutorIsBoundedAndReleasesIdleThreads() {
    int processors = Runtime.getRuntime().availableProcessors();
    ThreadPoolExecutor executor = GameHostChannels.callExecutor();
    try {
      assertThat(executor.getCorePoolSize()).isEqualTo(processors);
      assertThat(executor.getMaximumPoolSize()).isEqualTo(4 * processors);
      assertThat(executor.getKeepAliveTime(TimeUnit.SECONDS))
          .isEqualTo(GameHostChannels.CALL_EXECUTOR_KEEP_ALIVE_SECONDS);
      assertThat(executor.allowsCoreThreadTimeOut()).isTrue();
      assertThat(executor.getQueue()).isInstanceOf(java.util.concurrent.SynchronousQueue.class);
      assertThat(executor.getRejectedExecutionHandler())
          .isInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void manyChannelsShareTheTwoEventLoopThreads() throws Exception {
    GameHostChannels channels = new GameHostChannels(new GrpcCorrelationClientInterceptor());
    try {
      long before = grpcClientThreads();
      for (int i = 0; i < 6; i++) {
        ManagedChannel channel = channels.forAddress("127.0.0.1:" + (50_000 + i));
        channel.getState(true);
      }
      Thread.sleep(300);
      assertThat(grpcClientThreads() - before)
          .isLessThanOrEqualTo(GameHostChannels.EVENT_LOOP_THREADS);
    } finally {
      channels.shutdown();
    }
  }

  /** A host that is gone leaves an address that never answers; no player may wait for it. */
  @Test
  void aHostThatNeverAnswersIsGivenUpWithinSeconds() throws Exception {
    GameHostChannels channels = new GameHostChannels(new GrpcCorrelationClientInterceptor());
    List<Socket> waiting = new ArrayList<>();
    try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      fillBacklog(silent, waiting);
      GameHostServiceGrpc.GameHostServiceBlockingStub stub =
          GameHostServiceGrpc.newBlockingStub(
                  channels.forAddress("127.0.0.1:" + silent.getLocalPort()))
              .withDeadlineAfter(8, TimeUnit.SECONDS);

      assertThatThrownBy(() -> stub.resync(ResyncRequest.getDefaultInstance()))
          .isInstanceOfSatisfying(
              StatusRuntimeException.class,
              e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
    } finally {
      for (Socket socket : waiting) {
        socket.close();
      }
      channels.shutdown();
    }
  }

  /** Connects, and is never accepted, until the kernel drops the next connection request. */
  private static void fillBacklog(ServerSocket server, List<Socket> waiting) throws IOException {
    for (int i = 0; i < 16; i++) {
      Socket socket = new Socket();
      waiting.add(socket);
      try {
        socket.connect(server.getLocalSocketAddress(), 300);
      } catch (SocketTimeoutException e) {
        return;
      }
    }
    throw new IllegalStateException("the backlog never filled");
  }

  private static long grpcClientThreads() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(t -> t.getName().startsWith("grpc-client-worker-"))
        .count();
  }
}
