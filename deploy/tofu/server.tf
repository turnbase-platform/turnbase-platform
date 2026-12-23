locals {
  # A monthly subscription with no commitment, for the server and each of its options.
  monthly = { duration = "P1M", pricing_mode = "default" }

  # The catalogue makes one choice of each of these three mandatory.
  server_options = [
    "option-linux",
    "option-auto-backup-2027-1-model${var.server.model}", # the whole machine, once a week
    "option-storage-local-2027-model${var.server.model}",
  ]
}

# Creating this places a paid order.
resource "ovh_vps" "server" {
  display_name   = var.server.name
  ovh_subsidiary = var.ovh_subsidiary

  plan = [merge(local.monthly, {
    plan_code = "vps-2027-model${var.server.model}"
    configuration = [
      { label = "vps_datacenter", value = var.server.datacenter },
      { label = "vps_os", value = var.server.os },
    ]
  })]

  plan_option = [for code in local.server_options : merge(local.monthly, { plan_code = code, quantity = 1 })]

  lifecycle {
    # The database is on this machine. Destroying it ends the subscription, and a changed image or
    # key reinstalls it: both erase the disk.
    prevent_destroy = true
    ignore_changes  = [image_id, public_ssh_key]
  }
}

data "ovh_vps" "server" {
  service_name = ovh_vps.server.service_name
}

locals {
  # one() fails on a second IPv4 address instead of picking one.
  server_ipv4 = one([for ip in data.ovh_vps.server.ips : ip if !strcontains(ip, ":")])
}
