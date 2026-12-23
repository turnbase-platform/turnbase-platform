package io.turnbase.platform.seed;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * {@code local-environment.md} §6 — never a migration ({@code schema-migrations.md} §7). The test
 * users exist under {@code local} and {@code e2e} only; official games are deployed in any profile,
 * when {@code turnbase.seed.bundles-dir} names them.
 */
@Component
class SeedRunner implements ApplicationRunner {

  private final ObjectProvider<SocialSeed> socialSeed;
  private final GameBundleSeeder gameBundleSeeder;

  SeedRunner(ObjectProvider<SocialSeed> socialSeed, GameBundleSeeder gameBundleSeeder) {
    this.socialSeed = socialSeed;
    this.gameBundleSeeder = gameBundleSeeder;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    socialSeed.ifAvailable(SocialSeed::apply);
    gameBundleSeeder.apply();
  }
}
