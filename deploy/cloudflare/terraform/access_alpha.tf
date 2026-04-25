# TechPulse alpha — standard Access app for users + the Chrome extension.
#
# CORS settings here are the workaround for the Chrome-extension preflight-cookie
# trap documented in docs/security/extension-cors.md: cross-origin OPTIONS
# requests from chrome-extension://<id> don't carry the CF_Authorization
# cookie, so Access must answer the preflight itself with the right headers.

resource "cloudflare_zero_trust_access_application" "alpha" {
  account_id                = var.account_id
  name                      = "TechPulse alpha"
  domain                    = local.alpha_public_domain
  type                      = "self_hosted"
  session_duration          = var.alpha_session_duration
  auto_redirect_to_identity = false
  app_launcher_visible      = true

  cors_headers = {
    # Temporary alpha unblock for unpacked extension builds whose Chrome extension ID
    # is not stable yet. Replace with chrome-extension://<pinned-id> before beta.
    allowed_origins   = ["chrome-extension://*"]
    allowed_methods   = ["GET", "POST", "OPTIONS"]
    allowed_headers   = ["Content-Type", var.extension_request_id_header]
    allow_credentials = true
    max_age           = 600
  }

  policies = [
    { id = cloudflare_zero_trust_access_policy.alpha_testers.id },
  ]
}

# Standalone policy. Provider v5 detaches policies from apps so they can be
# reused / reordered without rebuilding the app.
resource "cloudflare_zero_trust_access_policy" "alpha_testers" {
  account_id = var.account_id
  name       = "Alpha testers"
  decision   = "allow"

  include = [
    for email in var.alpha_allowed_emails : {
      email = { email = email }
    }
  ]
}
