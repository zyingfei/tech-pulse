resource "cloudflare_zero_trust_device_posture_rule" "firewall_enabled" {
  account_id = var.account_id
  name       = "firewall-enabled"
  type       = "firewall"
  schedule   = "1h"

  input = {
    enabled = true
  }

  match = [
    { platform = "mac" },
    { platform = "windows" },
  ]
}

resource "cloudflare_zero_trust_device_posture_rule" "os_version_mac" {
  account_id = var.account_id
  name       = "os-version-mac"
  type       = "os_version"
  schedule   = "1h"

  input = {
    os       = "mac"
    version  = var.min_macos_version
    operator = ">="
  }
}

resource "cloudflare_zero_trust_device_posture_rule" "os_version_windows" {
  account_id = var.account_id
  name       = "os-version-windows"
  type       = "os_version"
  schedule   = "1h"

  input = {
    os       = "windows"
    version  = var.min_windows_version
    operator = ">="
  }
}
