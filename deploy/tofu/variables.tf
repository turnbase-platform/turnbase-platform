variable "state_passphrase" {
  description = "Encrypts the state and plan files. Give it as TF_VAR_state_passphrase. If it is lost, the state cannot be read."
  type        = string
  sensitive   = true

  validation {
    condition     = length(var.state_passphrase) >= 16
    error_message = "The passphrase needs at least 16 characters."
  }
}

variable "ovh_subsidiary" {
  description = "The OVHcloud company that bills the account, such as IE, FR or PL."
  type        = string

  validation {
    condition     = can(regex("^[A-Z]{2}$", var.ovh_subsidiary))
    error_message = "Two capital letters, as OVHcloud's API reports them for the account."
  }
}

variable "cloud_project_id" {
  description = "The Public Cloud project that holds the backups. Made by hand, because it carries the billing agreement."
  type        = string
}

variable "server" {
  description = "The one server. `model` is the number in OVHcloud's 2027 range: 2 is 4 vCores and 8 GB, 3 is 6 and 12."
  type = object({
    name       = optional(string, "turnbase")
    model      = optional(number, 2)
    datacenter = optional(string, "GRA")
    os         = optional(string, "Ubuntu 24.04")
  })
  default = {}

  validation {
    condition     = contains([2, 3, 4], var.server.model)
    error_message = "The model is 2, 3 or 4. Model 1 has 4 GB, too little for the whole stack."
  }

  validation {
    condition     = contains(["DE", "GRA", "SBG", "WAW"], var.server.datacenter)
    error_message = "The datacenter is DE, GRA, SBG or WAW: personal data stays in the EU."
  }
}

variable "platform" {
  description = "Where the platform is served: a DNS zone in the OVHcloud account, and a name in it (empty for the zone itself)."
  type = object({
    zone      = string
    subdomain = optional(string, "")
  })
}

variable "games" {
  description = "Where the games are served, each on its own name below this one. It must be a different domain (ADR-0007)."
  type = object({
    zone      = string
    subdomain = optional(string, "")
  })

  validation {
    condition     = lower(var.games.zone) != lower(var.platform.zone)
    error_message = "Games need a domain of their own, not the platform's (ADR-0007)."
  }
}

variable "backup" {
  description = "The bucket for the backups. Its name is unique across all of OVHcloud."
  type = object({
    bucket         = string
    region         = optional(string, "DE")
    retention_days = optional(number, 30)
  })

  validation {
    condition     = contains(["DE", "GRA", "SBG", "WAW"], var.backup.region)
    error_message = "The region is DE, GRA, SBG or WAW: personal data stays in the EU."
  }

  validation {
    condition     = var.backup.region != var.server.datacenter
    error_message = "Backups must not be in the server's own datacenter: one fire would take both."
  }

  validation {
    condition     = var.backup.retention_days >= 7 && var.backup.retention_days <= 30
    error_message = "Keep backups for 7 to 30 days. The list of deleted accounts, which a restore needs, goes back 35 days."
  }
}
