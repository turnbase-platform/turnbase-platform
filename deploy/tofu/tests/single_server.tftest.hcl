# Nothing here reaches OVHcloud: the provider is a mock and every answer is made up.
mock_provider "ovh" {
  mock_data "ovh_vps" {
    defaults = {
      ips = ["2001:db8::1", "192.0.2.10"]
    }
  }
}

variables {
  state_passphrase = "a-test-passphrase"
  ovh_subsidiary   = "IE"
  cloud_project_id = "project"
  platform         = { zone = "example.com", subdomain = "turnbase" }
  games            = { zone = "example-games.net" }
  backup           = { bucket = "example-backups" }
}

run "orders_one_monthly_server" {
  command = plan

  assert {
    condition     = ovh_vps.server.plan[0].plan_code == "vps-2027-model2"
    error_message = "The default is a VPS-2."
  }
  assert {
    condition = alltrue([
      for item in concat(ovh_vps.server.plan, ovh_vps.server.plan_option) :
      item.duration == "P1M" && item.pricing_mode == "default"
    ])
    error_message = "Everything ordered is monthly, without a commitment."
  }
  assert {
    condition = toset(ovh_vps.server.plan_option[*].plan_code) == toset([
      "option-linux", "option-auto-backup-2027-1-model2", "option-storage-local-2027-model2",
    ])
    error_message = "The order has the three mandatory options and nothing else."
  }
}

run "options_follow_the_model" {
  command = plan
  variables {
    server = { model = 3 }
  }

  assert {
    condition = toset(concat(ovh_vps.server.plan, ovh_vps.server.plan_option)[*].plan_code) == toset([
      "vps-2027-model3", "option-linux", "option-auto-backup-2027-1-model3", "option-storage-local-2027-model3",
    ])
    error_message = "The options belong to the ordered model."
  }
}

run "names_point_at_the_server" {
  # An apply against the mock: the address is only known afterwards.
  command = apply

  assert {
    condition     = ovh_domain_zone_record.platform.target == "192.0.2.10" && ovh_domain_zone_record.games.target == "192.0.2.10"
    error_message = "Both records hold the server's IPv4 address."
  }
  assert {
    condition     = ovh_domain_zone_record.platform.subdomain == "turnbase" && ovh_domain_zone_record.games.subdomain == "*"
    error_message = "One record for the platform, a wildcard for the games."
  }
  assert {
    condition     = output.platform_origin == "https://turnbase.example.com"
    error_message = "The platform's origin follows its record."
  }
  assert {
    condition     = output.game_frontend_origin_template == "https://{gameId}.example-games.net"
    error_message = "The games' origin follows their record."
  }
}

run "names_at_the_zone_and_below_a_subdomain" {
  command = plan
  variables {
    platform = { zone = "example.com" }
    games    = { zone = "example-games.net", subdomain = "play" }
  }

  assert {
    condition     = ovh_domain_zone_record.platform.subdomain == "" && ovh_domain_zone_record.games.subdomain == "*.play"
    error_message = "An empty subdomain is the zone itself."
  }
  assert {
    condition     = output.platform_origin == "https://example.com" && output.game_frontend_origin_template == "https://{gameId}.play.example-games.net"
    error_message = "The origins follow the records."
  }
}

run "backups_expire_and_the_server_cannot_delete_them" {
  command = plan

  assert {
    condition     = ovh_cloud_storage_object_bucket.backup.versioning.status == "ENABLED"
    error_message = "An overwritten backup must stay recoverable."
  }
  assert {
    condition = {
      for rule in ovh_cloud_storage_object_bucket_lifecycle.backup.rules :
      try(rule.filter.prefix, "") => rule.expiration.days if rule.status == "ENABLED" && try(rule.expiration.days, null) != null
    } == { "postgres/" = 30, "deleted-accounts/" = 40 }
    error_message = "Copies of the database expire after 30 days, the list of deleted accounts later, and game files never."
  }
  assert {
    condition = anytrue([
      for rule in ovh_cloud_storage_object_bucket_lifecycle.backup.rules :
      rule.status == "ENABLED" && try(rule.filter.prefix, null) == null && try(rule.noncurrent_version_expiration.noncurrent_days, null) == 30
    ])
    error_message = "A replaced file stays recoverable for 30 days."
  }
  assert {
    condition = toset(jsondecode(ovh_cloud_project_user_s3_policy.backup.policy).Statement[0].Action) == toset([
      "s3:PutObject", "s3:GetObject", "s3:ListBucket", "s3:GetBucketLocation", "s3:AbortMultipartUpload",
    ])
    error_message = "The server's user adds and reads backups, and does nothing else."
  }
  assert {
    condition = toset(jsondecode(ovh_cloud_project_user_s3_policy.backup.policy).Statement[0].Resource) == toset([
      "arn:aws:s3:::example-backups", "arn:aws:s3:::example-backups/*",
    ])
    error_message = "The server's user reaches this bucket only."
  }
}

run "refuses_one_domain_for_platform_and_games" {
  command = plan
  variables {
    games = { zone = "Example.com", subdomain = "games" }
  }
  expect_failures = [var.games]
}

run "refuses_backups_beside_the_server" {
  command = plan
  variables {
    backup = { bucket = "example-backups", region = "GRA" }
  }
  expect_failures = [var.backup]
}

run "refuses_a_datacenter_outside_the_eu" {
  command = plan
  variables {
    server = { datacenter = "BHS" }
  }
  expect_failures = [var.server]
}

run "refuses_a_server_too_small_for_the_stack" {
  command = plan
  variables {
    server = { model = 1 }
  }
  expect_failures = [var.server]
}
