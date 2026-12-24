package io.turnbase.platform.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

class GameHostLoadMetricsTest {

  private final HostRegistry registry = mock(HostRegistry.class);
  private final OrchestrationProperties properties = mock(OrchestrationProperties.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final GameHostLoadMetrics metrics = new GameHostLoadMetrics(registry, properties, meters);

  /** A scrape that waits for Redis makes the Platform look down whenever Redis is. */
  @Test
  void readingTheGaugesNeverAsksRedis() {
    assertThat(gauge("live")).isZero();
    assertThat(gauge("sessions.active")).isZero();
    assertThat(gauge("sessions.utilization")).isZero();
    assertThat(gauge("memory.max.percent")).isZero();

    verifyNoInteractions(registry);
  }

  @Test
  void theLastKnownLoadStaysWhileRedisCannotAnswer() {
    when(properties.maxSessionsPerHost()).thenReturn(50);
    when(registry.loads())
        .thenReturn(List.of(new HostRegistry.HostLoad("a", 30, 40, false)))
        .thenThrow(new QueryTimeoutException("Redis command timed out"));
    metrics.refresh();

    assertThatThrownBy(metrics::refresh).isInstanceOf(QueryTimeoutException.class);

    assertThat(gauge("live")).isEqualTo(1);
    assertThat(gauge("sessions.active")).isEqualTo(30);
    assertThat(gauge("sessions.utilization")).isEqualTo(0.6);
    assertThat(gauge("memory.max.percent")).isEqualTo(40);
  }

  private double gauge(String name) {
    return meters.get("turnbase.gamehost." + name).gauge().value();
  }
}
