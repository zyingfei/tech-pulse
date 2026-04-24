variable "account_id" {
  description = "Cloudflare account ID that owns the Zero Trust org."
  type        = string
}

variable "zone_id" {
  description = "Cloudflare zone ID for the parent domain (e.g. techpulse.example.com)."
  type        = string
}

variable "domain" {
  description = "Parent domain that hosts the alpha cluster. Hostnames are <prefix>.techpulse.<domain>."
  type        = string
}

variable "alpha_hostname" {
  description = "Public hostname for the standard alpha surface (gateway + extension)."
  type        = string
}

variable "admin_hostname" {
  description = "Public hostname for the stricter admin surface."
  type        = string
}

variable "gateway_origin" {
  description = "In-cluster URL the tunnel forwards to. Resolved by cloudflared inside the k3s pod network."
  type        = string
  default     = "http://gateway:8080"
}

variable "tunnel_name" {
  description = "Cloudflare Tunnel name. Lower-case, hyphenated."
  type        = string
  default     = "techpulse-alpha"
}

variable "tunnel_secret" {
  description = <<-EOT
    Base64-encoded 32-byte secret used to authenticate the tunnel daemon. Generate with:
      head -c 32 /dev/urandom | base64
    Marked sensitive; pass via env var TF_VAR_tunnel_secret, NEVER commit.
  EOT
  type        = string
  sensitive   = true
}

variable "alpha_allowed_emails" {
  description = "Email allowlist for the standard alpha Access policy."
  type        = list(string)
}

variable "admin_allowed_emails" {
  description = "Email allowlist for the admin Access policy. Should be a subset of alpha_allowed_emails."
  type        = list(string)
}

variable "alpha_session_duration" {
  description = "How long an authenticated session lives on the alpha app."
  type        = string
  default     = "8h"
}

variable "admin_session_duration" {
  description = "How long an authenticated session lives on the admin app."
  type        = string
  default     = "1h"
}

variable "min_macos_version" {
  description = "Minimum macOS version allowed by the admin Access device posture policy."
  type        = string
  default     = "14.0.0"
}

variable "min_windows_version" {
  description = "Minimum Windows version allowed by the admin Access device posture policy."
  type        = string
  default     = "10.0.22000"
}

variable "extension_id" {
  description = <<-EOT
    Chrome extension ID hosted at chrome-extension://<id>. CORS allows preflight cookies
    from this origin only. See docs/security/extension-cors.md for the rationale.
  EOT
  type        = string
}

variable "extension_request_id_header" {
  description = "Custom header the browser companion sends; must appear in Access CORS allowed_headers."
  type        = string
  default     = "X-TechPulse-Request-Id"
}
