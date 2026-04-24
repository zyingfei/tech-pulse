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
}

resource "cloudflare_zero_trust_tunnel_cloudflared_config" "alpha" {
  account_id = var.account_id
  tunnel_id  = cloudflare_zero_trust_tunnel_cloudflared.alpha.id

  config = {
    ingress = [
      {
        hostname = var.alpha_hostname
        service  = var.gateway_origin
      },
      {
        hostname = var.admin_hostname
        service  = var.gateway_origin
      },
      # Catch-all is mandatory and must be last.
      {
        service = "http_status:404"
      },
    ]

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
  zone_id = var.zone_id
  name    = var.alpha_hostname
  type    = "CNAME"
  content = "${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
  proxied = true
  ttl     = 1
}

resource "cloudflare_dns_record" "admin" {
  zone_id = var.zone_id
  name    = var.admin_hostname
  type    = "CNAME"
  content = "${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
  proxied = true
  ttl     = 1
}
