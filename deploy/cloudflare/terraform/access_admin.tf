# TechPulse admin alpha — stricter Access app.
# Shorter session + MFA required. No CORS (admin is browser-only, never the extension).

resource "cloudflare_zero_trust_access_application" "admin" {
  account_id                = var.account_id
  name                      = "TechPulse admin alpha"
  domain                    = local.admin_public_domain
  type                      = "self_hosted"
  session_duration          = var.admin_session_duration
  auto_redirect_to_identity = false
  app_launcher_visible      = false

  policies = [
    { id = cloudflare_zero_trust_access_policy.admin_only.id },
  ]
}

resource "cloudflare_zero_trust_access_policy" "admin_only" {
  account_id = var.account_id
  name       = "Admin only"
  decision   = "allow"

  include = [
    for email in var.admin_allowed_emails : {
      email = { email = email }
    }
  ]

  require = [
    {
      auth_method = { auth_method = "mfa" }
    },
    {
      device_posture = { integration_uid = cloudflare_zero_trust_device_posture_rule.firewall_enabled.id }
    },
    {
      device_posture = { integration_uid = cloudflare_zero_trust_device_posture_rule.os_version_mac.id }
    },
    {
      device_posture = { integration_uid = cloudflare_zero_trust_device_posture_rule.os_version_windows.id }
    },
  ]
}
