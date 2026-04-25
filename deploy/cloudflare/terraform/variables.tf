variable "account_id" {
  description = "Cloudflare account ID that owns the Zero Trust org."
  type        = string
}

variable "zone_id" {
  description = "Cloudflare zone ID for the parent domain (e.g. techpulse.example.com)."
  type        = string
  default     = ""
}

variable "domain" {
  description = "Parent domain that hosts the alpha cluster. Hostnames are <prefix>.techpulse.<domain>."
  type        = string
  default     = ""
}

variable "alpha_hostname" {
  description = "Public hostname for the standard alpha surface (gateway + extension)."
  type        = string
  default     = ""
}

variable "admin_hostname" {
  description = "Public hostname for the stricter admin surface."
  type        = string
  default     = ""
}

variable "backend_mode" {
  description = "Which external topology to provision. custom-domain = proxied DNS CNAMEs on a user-owned zone -> tunnel (original path, requires var.zone_id + var.domain + hostnames). pages-worker = Workers script acting as proxy on *.workers.dev -> tunnel via cfargotunnel.com (zero-domain-cost path). Default preserves original behavior."
  type        = string
  default     = "custom-domain"

  validation {
    condition     = contains(["custom-domain", "pages-worker"], var.backend_mode)
    error_message = "backend_mode must be one of: custom-domain, pages-worker."
  }
}

variable "workers_subdomain" {
  description = "Workers.dev subdomain for pages-worker mode, from Cloudflare dashboard: Workers & Pages -> Overview -> the <your-account>.workers.dev line. Required only when backend_mode = \"pages-worker\"."
  type        = string
  default     = null
}

variable "pages_project_enabled" {
  description = "Whether Terraform should create/manage the Cloudflare Pages project for the external alpha frontend."
  type        = bool
  default     = false
}

variable "pages_project_name" {
  description = "Cloudflare Pages project name for the external alpha frontend."
  type        = string
  default     = "techpulse-alpha"
}

variable "pages_access_enabled" {
  description = "Whether Terraform should protect the Pages production hostname with a Cloudflare Access application."
  type        = bool
  default     = true
}

variable "pages_project_production_branch" {
  description = "Git branch Cloudflare Pages treats as production when using connected Git builds or direct deployments with a branch label."
  type        = string
  default     = "main"
}

variable "alpha_worker_script_name" {
  description = "Workers script name for the standard alpha proxy in pages-worker mode."
  type        = string
  default     = "techpulse-alpha-proxy"
}

variable "alpha_proxy_origin" {
  description = "Origin URL used by the Pages Function when constructing requests for the ALPHA_PROXY service binding."
  type        = string
  default     = "https://alpha.techpulse.example"
}

variable "admin_worker_script_name" {
  description = "Workers script name for the admin alpha proxy in pages-worker mode."
  type        = string
  default     = "techpulse-admin-alpha-proxy"
}

variable "worker_compatibility_date" {
  description = "Cloudflare Workers runtime compatibility date for pages-worker proxy scripts."
  type        = string
  default     = "2026-04-01"
}

variable "gateway_origin" {
  description = "In-cluster URL the tunnel forwards to. Resolved by cloudflared inside the k3s pod network."
  type        = string
  default     = "http://gateway:8080"
}

variable "gateway_vpc_service_name" {
  description = "Workers VPC connectivity service name for the alpha gateway."
  type        = string
  default     = "techpulse-alpha-gateway"
}

variable "gateway_vpc_hostname" {
  description = "Hostname cloudflared resolves inside the alpha network for the Workers VPC gateway service."
  type        = string
  default     = "gateway.techpulse.svc.cluster.local"
}

variable "gateway_vpc_http_port" {
  description = "HTTP port exposed by the alpha gateway service for Workers VPC."
  type        = number
  default     = 8080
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
