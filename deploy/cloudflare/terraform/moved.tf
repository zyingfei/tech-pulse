moved {
  from = cloudflare_dns_record.alpha
  to   = cloudflare_dns_record.alpha[0]
}

moved {
  from = cloudflare_dns_record.admin
  to   = cloudflare_dns_record.admin[0]
}
