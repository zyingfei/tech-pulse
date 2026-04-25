output "tunnel_id" {
  description = "Cloudflare Tunnel ID."
  value       = cloudflare_zero_trust_tunnel_cloudflared.alpha.id
}

output "tunnel_cname_target" {
  description = "Argo edge hostname the proxied DNS records point at."
  value       = "${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
}

output "gateway_vpc_service_id" {
  description = "Workers VPC service ID for the alpha gateway when backend_mode = pages-worker."
  value       = try(cloudflare_connectivity_directory_service.alpha_gateway[0].service_id, null)
}

output "tunnel_token" {
  description = <<-EOT
    cloudflared --token value. Inject into the cloudflared Deployment as a Secret:
      kubectl -n techpulse create secret generic cloudflared-token --from-literal=token=<value>
    Retrieve via:
      terraform output -raw tunnel_token
  EOT
  value       = data.cloudflare_zero_trust_tunnel_cloudflared_token.alpha.token
  sensitive   = true
}

output "alpha_aud" {
  description = "AUD tag for the alpha Access app. Inject into the gateway as CLOUDFLARE_ACCESS_AUD."
  value       = cloudflare_zero_trust_access_application.alpha.aud
  sensitive   = true
}

output "admin_aud" {
  description = "AUD tag for the admin Access app."
  value       = cloudflare_zero_trust_access_application.admin.aud
  sensitive   = true
}

output "pages_frontend_url" {
  description = "Cloudflare Pages production URL for the external alpha frontend."
  value       = var.pages_project_enabled ? "https://${local.pages_frontend_domain}" : null
}

output "pages_frontend_aud" {
  description = "AUD tag for the Pages frontend Access app. Include it in CLOUDFLARE_ACCESS_AUDS when pages_access_enabled is true."
  value       = try(cloudflare_zero_trust_access_application.pages_frontend[0].aud, null)
  sensitive   = true
}
