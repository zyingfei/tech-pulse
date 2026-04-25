locals {
  pages_frontend_domain = "${var.pages_project_name}.pages.dev"
  pages_frontend_env_vars = {
    VITE_GRAPHQL_ENDPOINT = {
      type  = "plain_text"
      value = "/graphql"
    }
    VITE_ENABLE_MOCK_FALLBACK = {
      type  = "plain_text"
      value = "false"
    }
    ALPHA_PROXY_ORIGIN = {
      type  = "plain_text"
      value = var.alpha_proxy_origin
    }
  }
  pages_frontend_services = {
    ALPHA_PROXY = {
      service = var.alpha_worker_script_name
    }
  }
  pages_frontend_deployment_config = {
    compatibility_date = var.worker_compatibility_date
    env_vars           = local.pages_frontend_env_vars
    services           = local.pages_frontend_services
  }
}

resource "cloudflare_pages_project" "frontend" {
  count = var.pages_project_enabled ? 1 : 0

  account_id        = var.account_id
  name              = var.pages_project_name
  production_branch = var.pages_project_production_branch

  build_config = {
    root_dir        = "frontend"
    build_command   = "npm ci && npm run build"
    destination_dir = "dist"
    build_caching   = true
  }

  deployment_configs = {
    preview    = local.pages_frontend_deployment_config
    production = local.pages_frontend_deployment_config
  }

  lifecycle {
    precondition {
      condition     = trimspace(var.pages_project_name) != ""
      error_message = "pages_project_name is required when pages_project_enabled is true."
    }
  }
}

resource "cloudflare_zero_trust_access_application" "pages_frontend" {
  count = var.pages_project_enabled && var.pages_access_enabled ? 1 : 0

  account_id                = var.account_id
  name                      = "TechPulse alpha frontend"
  domain                    = local.pages_frontend_domain
  type                      = "self_hosted"
  session_duration          = var.alpha_session_duration
  auto_redirect_to_identity = false
  app_launcher_visible      = true

  policies = [
    { id = cloudflare_zero_trust_access_policy.alpha_testers.id },
  ]
}
