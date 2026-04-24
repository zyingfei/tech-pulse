provider "cloudflare" {
  # API token is read from the CLOUDFLARE_API_TOKEN env var.
  # Required scopes (Zero Trust + Tunnel + DNS):
  #   - Account.Cloudflare Tunnel:Edit
  #   - Account.Access: Apps and Policies:Edit
  #   - Zone.DNS:Edit
}
