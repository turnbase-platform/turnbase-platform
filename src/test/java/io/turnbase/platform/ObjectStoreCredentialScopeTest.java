package io.turnbase.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * ADR-0028: each service has a key of its own in the object store, limited to what it does there,
 * and no service holds the administrator's. These are text checks over the files the stack is
 * started from, so a change that widens a key fails the build. What the store then enforces is
 * checked by {@code deploy/compose/object-store/test.sh}.
 */
class ObjectStoreCredentialScopeTest {

  private static final Path COMPOSE = Path.of("deploy/compose/docker-compose.yml");
  private static final Path START = Path.of("deploy/compose/object-store/start.sh");
  private static final Path HELM = Path.of("deploy/helm/turnbase/templates");

  @Test
  void inComposeOnlyTheStoreAndTheStepThatMakesTheBucketHoldTheAdministratorsKey()
      throws IOException {
    String compose = Files.readString(COMPOSE);

    List<String> holders =
        Pattern.compile("(?m)^  (?=[a-z][a-z0-9-]*:$)")
            .splitAsStream(compose)
            .filter(service -> service.contains("OBJECT_STORE_ADMIN_"))
            .map(service -> service.substring(0, service.indexOf(':')))
            .toList();

    assertThat(holders).containsExactly("object-store", "object-store-init");
  }

  @Test
  void inComposeTheGameHostHoldsItsOwnKeyAndNotThePlatforms() throws IOException {
    String compose = Files.readString(COMPOSE);
    String gameHost = compose.substring(compose.indexOf("\n  gamehost:\n") + 1);
    gameHost = gameHost.substring(0, gameHost.indexOf("\n\n"));

    assertThat(gameHost)
        .contains("${TURNBASE_GAMEHOST_ARTIFACT_STORE_ACCESS_KEY:")
        .contains("${TURNBASE_GAMEHOST_ARTIFACT_STORE_SECRET_KEY:")
        .doesNotContain("${TURNBASE_ARTIFACT_STORE_ACCESS_KEY")
        .doesNotContain("${TURNBASE_ARTIFACT_STORE_SECRET_KEY");
  }

  @Test
  void theApplicationKnowsNoAdministratorOfTheStore() throws IOException {
    assertThat(Files.readString(Path.of("src/main/resources/application.yml")))
        .doesNotContain("OBJECT_STORE_ADMIN");
  }

  @Test
  void theServicesKeysAreLimitedToTheBucketAndTheGameHostsToReadingBackends() throws IOException {
    String start = Files.readString(START);

    assertThat(actionsOf(start, "platform"))
        .isEqualTo("\"Read:$bucket\", \"Write:$bucket\", \"List:$bucket\"");
    assertThat(actionsOf(start, "gamehost")).isEqualTo("\"Read:$bucket/artifacts/*\"");
  }

  @Test
  void nothingButTheS3PortListensOutsideTheStoresContainer() throws IOException {
    assertThat(Files.readString(START))
        .contains("-ip.bind=127.0.0.1")
        .contains("-s3.port.iceberg=0")
        .contains("-s3.port.lance=0")
        .contains("-master.telemetry=false");
  }

  @Test
  void inTheChartEachServicesSecretHoldsItsOwnKey() throws IOException {
    assertThat(lines(HELM.resolve("platform-secret.yaml"), "TURNBASE_ARTIFACT_STORE_"))
        .hasSize(2)
        .allMatch(l -> l.contains(".Values.objectStore.app"));
    assertThat(lines(HELM.resolve("gamehost-secret.yaml"), "TURNBASE_ARTIFACT_STORE_"))
        .hasSize(2)
        .allMatch(l -> l.contains(".Values.objectStore.gamehost"));
  }

  private static String actionsOf(String start, String identity) {
    var matcher =
        Pattern.compile(
                "\"name\": \"" + identity + "\".*?\"actions\": \\[([^\\]]*)\\]", Pattern.DOTALL)
            .matcher(start);
    assertThat(matcher.find()).as("identity %s", identity).isTrue();
    return matcher.group(1);
  }

  private static List<String> lines(Path file, String needle) throws IOException {
    return Files.readAllLines(file).stream()
        .filter(l -> !l.stripLeading().startsWith("#"))
        .filter(l -> l.contains(needle))
        .toList();
  }
}
