# Cloudflare Tunnel — remotely-managed config.
#
# Switching the alpha cluster to remotely-managed config means the in-cluster
# tunnel.yml ConfigMap (deploy/k3s/cloudflared.yaml) becomes obsolete: the
# cloudflared daemon runs with `--token <tunnel_token>` and pulls its ingress
# rules from the Cloudflare API. See README.md for the migration path.

resource "cloudflare_zero_trust_tunnel_cloudflared" "alpha" {
  account_id    = var.account_id
  name          = var.tunnel_name
  tunnel_secret = var.tunnel_secret
  config_src    = "cloudflare"

  lifecycle {
    precondition {
      condition = (
        var.backend_mode != "custom-domain" ||
        alltrue([
          trimspace(var.zone_id) != "",
          trimspace(var.domain) != "",
          trimspace(var.alpha_hostname) != "",
          trimspace(var.admin_hostname) != "",
        ])
      )
      error_message = "custom-domain mode requires zone_id, domain, alpha_hostname, and admin_hostname."
    }

    precondition {
      condition     = var.backend_mode != "pages-worker" || trimspace(coalesce(var.workers_subdomain, "")) != ""
      error_message = "pages-worker mode requires workers_subdomain."
    }
  }
}

resource "cloudflare_zero_trust_tunnel_cloudflared_config" "alpha" {
  account_id = var.account_id
  tunnel_id  = cloudflare_zero_trust_tunnel_cloudflared.alpha.id

  config = {
    ingress = local.tunnel_ingress

    origin_request = {
      connect_timeout        = 10
      no_tls_verify          = false
      keep_alive_connections = 10
      keep_alive_timeout     = 90
    }
  }
}

# Token used by cloudflared --token. Sensitive output.
data "cloudflare_zero_trust_tunnel_cloudflared_token" "alpha" {
  account_id = var.account_id
  tunnel_id  = cloudflare_zero_trust_tunnel_cloudflared.alpha.id
}

# DNS records — proxied CNAMEs pointing at the tunnel's argo edge hostname.
resource "cloudflare_dns_record" "alpha" {
  count = var.backend_mode == "custom-domain" ? 1 : 0

  zone_id = var.zone_id
  name    = var.alpha_hostname
  type    = "CNAME"
  content = "${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
  proxied = true
  ttl     = 1
}

resource "cloudflare_dns_record" "admin" {
  count = var.backend_mode == "custom-domain" ? 1 : 0

  zone_id = var.zone_id
  name    = var.admin_hostname
  type    = "CNAME"
  content = "${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
  proxied = true
  ttl     = 1
}
