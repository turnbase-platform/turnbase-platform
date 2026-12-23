terraform {
  # 1.9 brought validation rules that compare two variables.
  required_version = ">= 1.9.0"

  required_providers {
    ovh = {
      source = "ovh/ovh"
      # Exact: this provider places paid orders. Version 3 was a release candidate on 2026-12-23.
      version = "2.27.0"
    }
  }

  # The state holds the backup credential's secret key, so it is never written in plain text.
  encryption {
    key_provider "pbkdf2" "passphrase" {
      passphrase = var.state_passphrase
    }
    method "aes_gcm" "default" {
      keys = key_provider.pbkdf2.passphrase
    }
    state {
      method   = method.aes_gcm.default
      enforced = true
    }
    plan {
      method   = method.aes_gcm.default
      enforced = true
    }
  }
}

# Credentials come from the environment only (OVH_APPLICATION_KEY, OVH_APPLICATION_SECRET, OVH_CONSUMER_KEY).
provider "ovh" {
  endpoint = "ovh-eu"
}
