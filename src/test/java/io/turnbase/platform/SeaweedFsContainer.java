package io.turnbase.platform;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * The object store of the local stack (ADR-0028), with the same arguments and the same 512 MB of
 * memory. Its one user has every right; what a service may do with its own key is tested where that
 * key is defined.
 */
public final class SeaweedFsContainer extends GenericContainer<SeaweedFsContainer> {

  public static final String IMAGE =
      "chrislusf/seaweedfs:4.59"
          + "@sha256:99e4fa17c0e5e449e75faa67957a6216b4c342f9c5ab868474c25d5f028c3aef";

  private static final int S3_PORT = 8333;
  private static final long MEMORY_BYTES = 512L * 1024 * 1024;
  private static final String USER_NAME = "test-admin";
  private static final String PASSWORD = "test-admin-secret";

  public SeaweedFsContainer() {
    super(DockerImageName.parse(IMAGE));
    withExposedPorts(S3_PORT);
    withCopyToContainer(
        Transferable.of(
            """
            {"identities": [{"name": "admin",
              "credentials": [{"accessKey": "%s", "secretKey": "%s"}],
              "actions": ["Admin", "Read", "Write", "List", "Tagging"]}]}
            """
                .formatted(USER_NAME, PASSWORD)),
        "/etc/seaweedfs/s3.json");
    withCommand(
        "server",
        "-dir=/data",
        "-s3",
        "-s3.config=/etc/seaweedfs/s3.json",
        // Its internal services have no password, so only the S3 port listens outside.
        "-ip=127.0.0.1",
        "-ip.bind=127.0.0.1",
        "-s3.ip.bind=0.0.0.0",
        "-s3.port.iceberg=0",
        "-s3.port.lance=0",
        "-master.telemetry=false",
        "-master.volumeSizeLimitMB=1024",
        "-volume.max=20");
    limitMemory(MEMORY_BYTES);
    waitingFor(Wait.forHttp("/healthz").forPort(S3_PORT).forStatusCode(200));
  }

  /**
   * Keeps the data on a disk of this size, to see what happens when it is full. The disk lives in
   * memory and counts as the container's, so the limit grows with it.
   */
  public SeaweedFsContainer withDataTmpfs(int megabytes) {
    limitMemory(MEMORY_BYTES + megabytes * 1024L * 1024);
    return withTmpFs(Map.of("/data", "size=" + megabytes + "m"));
  }

  private void limitMemory(long bytes) {
    withCreateContainerCmdModifier(
        command -> command.getHostConfig().withMemory(bytes).withMemorySwap(bytes));
  }

  /** Read from Docker each time, because a container that is started again gets another port. */
  public String getS3URL() {
    Ports.Binding[] bindings =
        getCurrentContainerInfo()
            .getNetworkSettings()
            .getPorts()
            .getBindings()
            .get(ExposedPort.tcp(S3_PORT));
    if (bindings == null) {
      throw new IllegalStateException("the object store is not running");
    }
    return "http://" + getHost() + ":" + bindings[0].getHostPortSpec();
  }

  public String getUserName() {
    return USER_NAME;
  }

  public String getPassword() {
    return PASSWORD;
  }

  /** Ends the store without giving it time to write anything. */
  public void kill() {
    getDockerClient().killContainerCmd(getContainerId()).exec();
  }

  /** Starts a killed store again with the data it had. */
  public void startAgain() {
    getDockerClient().startContainerCmd(getContainerId()).exec();
    URI health = URI.create(getS3URL() + "/healthz");
    Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
    try (HttpClient http = HttpClient.newHttpClient()) {
      while (Instant.now().isBefore(deadline)) {
        try {
          if (http.send(HttpRequest.newBuilder(health).build(), BodyHandlers.discarding())
                  .statusCode()
              == 200) {
            return;
          }
        } catch (IOException notYet) {
          // Asked again below until the deadline.
        }
        Thread.sleep(200);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    throw new IllegalStateException("the object store did not come back");
  }
}
