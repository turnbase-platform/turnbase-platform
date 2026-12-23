# IPv4 only. An AAAA record needs a proxy that is shown to pass on IPv6 client addresses first:
# otherwise all IPv6 users share one rate limit (hosted-environment.md §4).

resource "ovh_domain_zone_record" "platform" {
  zone      = var.platform.zone
  subdomain = var.platform.subdomain
  fieldtype = "A"
  ttl       = 300
  target    = local.server_ipv4
}

# One name per game, so that games are isolated from each other in the browser.
resource "ovh_domain_zone_record" "games" {
  zone      = var.games.zone
  subdomain = trimsuffix("*.${var.games.subdomain}", ".")
  fieldtype = "A"
  ttl       = 300
  target    = local.server_ipv4
}
