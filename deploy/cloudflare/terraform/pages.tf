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
    preview = {
      env_vars = local.pages_frontend_env_vars
    }

    production = {
      env_vars = local.pages_frontend_env_vars
    }
  }

  source = {
    type = "github"
    config = {
      owner                          = var.pages_project_source_owner
      repo_name                      = var.pages_project_source_repo_name
      production_branch              = var.pages_project_production_branch
      production_deployments_enabled = true
      preview_deployment_setting     = var.pages_project_preview_deployment_setting
      pr_comments_enabled            = false
      path_includes                  = var.pages_project_path_includes
    }
  }

  lifecycle {
    precondition {
      condition     = trimspace(var.pages_project_name) != ""
      error_message = "pages_project_name is required when pages_project_enabled is true."
    }

    precondition {
      condition     = trimspace(var.pages_project_source_owner) != "" && trimspace(var.pages_project_source_repo_name) != ""
      error_message = "pages_project_source_owner and pages_project_source_repo_name are required when pages_project_enabled is true."
    }
  }
}
