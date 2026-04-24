output "tunnel_id" {
  description = "Cloudflare Tunnel ID."
  value       = cloudflare_zero_trust_tunnel_cloudflared.alpha.id
}

output "tunnel_cname_target" {
  description = "Argo edge hostname the proxied DNS records point at."
  value       = "${cloudflare_zero_trust_tunnel_cloudflared.alpha.id}.cfargotunnel.com"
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

output "alpha_graphql_endpoint" {
  description = "GraphQL endpoint compiled into the Cloudflare Pages frontend when pages_project_enabled is true."
  value       = local.alpha_graphql_endpoint
}

output "pages_frontend_url" {
  description = "Cloudflare Pages production URL for the alpha frontend, when enabled."
  value       = var.pages_project_enabled ? local.pages_frontend_origin : null
}
