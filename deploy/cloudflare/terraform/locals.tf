locals {
  tunnel_origin          = "https://${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
  workers_subdomain      = var.workers_subdomain == null ? "" : var.workers_subdomain
  alpha_graphql_endpoint = "https://${local.alpha_public_domain}/graphql"

  pages_frontend_origin = (
    var.pages_project_enabled
    ? "https://${cloudflare_pages_project.frontend[0].subdomain}"
    : null
  )

  alpha_cors_allowed_origins = concat(
    ["chrome-extension://${var.extension_id}"],
    var.pages_project_enabled ? [local.pages_frontend_origin] : [],
    var.alpha_extra_cors_allowed_origins,
  )

  pages_frontend_env_vars = {
    VITE_GRAPHQL_ENDPOINT = {
      type  = "plain_text"
      value = local.alpha_graphql_endpoint
    }
    VITE_ENABLE_MOCK_FALLBACK = {
      type  = "plain_text"
      value = "false"
    }
  }

  alpha_public_domain = (
    var.backend_mode == "custom-domain"
    ? var.alpha_hostname
    : "${var.alpha_worker_script_name}.${local.workers_subdomain}"
  )
  admin_public_domain = (
    var.backend_mode == "custom-domain"
    ? var.admin_hostname
    : "${var.admin_worker_script_name}.${local.workers_subdomain}"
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
