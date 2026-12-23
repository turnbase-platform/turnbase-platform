output "server_ipv4" {
  description = "The server's address."
  value       = local.server_ipv4
}

output "platform_origin" {
  description = "TURNBASE_PLATFORM_ORIGIN of the installation."
  value       = "https://${trimprefix("${var.platform.subdomain}.${var.platform.zone}", ".")}"
}

output "game_frontend_origin_template" {
  description = "The games' origin; the platform fills in {gameId}."
  value       = "https://{gameId}.${trimprefix("${var.games.subdomain}.${var.games.zone}", ".")}"
}

output "backup" {
  description = "What the backup job on the server needs."
  value = {
    bucket     = var.backup.bucket
    region     = var.backup.region
    access_key = ovh_cloud_project_user_s3_credential.backup.access_key_id
    secret_key = ovh_cloud_project_user_s3_credential.backup.secret_access_key
  }
  sensitive = true
}
