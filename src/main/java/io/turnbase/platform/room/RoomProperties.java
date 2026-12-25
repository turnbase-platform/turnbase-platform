package io.turnbase.platform.room;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * local-environment.md §7.1. The two {@code lease} values are a pair: {@code renewInterval ≪ ttl}
 * must hold, so that one missed renewal does not cost the instance its rooms.
 */
@ConfigurationProperties(prefix = "turnbase.room")
public record RoomProperties(
    Duration gracePeriod,
    Duration migrationWindow,
    Duration idleWindow,
    int spectatorCapacity,
    Lease lease) {

  public record Lease(Duration ttl, Duration renewInterval) {}
}
