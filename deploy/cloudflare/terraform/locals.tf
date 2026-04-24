locals {
  tunnel_origin = "https://${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"

  alpha_public_domain = (
    var.backend_mode == "custom-domain"
    ? var.alpha_hostname
    : "${var.alpha_worker_script_name}.${coalesce(var.workers_subdomain, "")}"
  )
  admin_public_domain = (
    var.backend_mode == "custom-domain"
    ? var.admin_hostname
    : "${var.admin_worker_script_name}.${coalesce(var.workers_subdomain, "")}"
  )

  custom_domain_ingress = [
    {
      hostname = var.alpha_hostname
      service  = var.gateway_origin
    },
    {
      hostname = var.admin_hostname
      service  = var.gateway_origin
    },
  ]

  pages_worker_ingress = [
    {
      service = var.gateway_origin
    },
  ]

  tunnel_ingress = concat(
    var.backend_mode == "custom-domain" ? local.custom_domain_ingress : local.pages_worker_ingress,
    [
      # Catch-all is mandatory and must be last.
      {
        service = "http_status:404"
      },
    ],
  )
}
