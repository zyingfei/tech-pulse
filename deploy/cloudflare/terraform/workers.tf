resource "cloudflare_workers_script" "alpha_proxy" {
  count = var.backend_mode == "pages-worker" ? 1 : 0

  account_id         = var.account_id
  script_name        = var.alpha_worker_script_name
  content_file       = "${path.module}/worker/alpha_proxy.js"
  content_sha256     = filesha256("${path.module}/worker/alpha_proxy.js")
  content_type       = "application/javascript+module"
  main_module        = "alpha_proxy.js"
  compatibility_date = var.worker_compatibility_date

  bindings = [
    {
      name = "TUNNEL_ORIGIN"
      type = "plain_text"
      text = local.tunnel_origin
    },
  ]
}

resource "cloudflare_workers_script" "admin_proxy" {
  count = var.backend_mode == "pages-worker" ? 1 : 0

  account_id         = var.account_id
  script_name        = var.admin_worker_script_name
  content_file       = "${path.module}/worker/alpha_proxy.js"
  content_sha256     = filesha256("${path.module}/worker/alpha_proxy.js")
  content_type       = "application/javascript+module"
  main_module        = "alpha_proxy.js"
  compatibility_date = var.worker_compatibility_date

  bindings = [
    {
      name = "TUNNEL_ORIGIN"
      type = "plain_text"
      text = local.tunnel_origin
    },
  ]
}

resource "cloudflare_workers_script_subdomain" "alpha_proxy" {
  count = var.backend_mode == "pages-worker" ? 1 : 0

  account_id       = var.account_id
  script_name      = var.alpha_worker_script_name
  enabled          = true
  previews_enabled = false

  depends_on = [cloudflare_workers_script.alpha_proxy]
}

resource "cloudflare_workers_script_subdomain" "admin_proxy" {
  count = var.backend_mode == "pages-worker" ? 1 : 0

  account_id       = var.account_id
  script_name      = var.admin_worker_script_name
  enabled          = true
  previews_enabled = false

  depends_on = [cloudflare_workers_script.admin_proxy]
}
