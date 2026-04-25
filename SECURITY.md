# Security Policy

## Supported Branches

Security fixes are accepted for `main`. Alpha and feature branches are not
supported release lines.

## Reporting a Vulnerability

Please do not open a public issue for a suspected vulnerability. Report it
privately to the repository maintainers with:

- a short description of the impact,
- affected components or paths,
- reproduction steps or proof-of-concept details, and
- any logs or screenshots that do not contain secrets.

The maintainers will acknowledge the report, triage severity, and coordinate a
fix before public disclosure.

## Alpha Exposure Rules

Do not expose an alpha TechPulse deployment to the public internet unless it is
behind Cloudflare Access or an equivalent deny-by-default access layer. The
gateway is the only intended external service; databases, queues, Meilisearch,
admin APIs, and internal gRPC services must remain private to the cluster.

Never commit live credentials, Cloudflare account identifiers, access tokens,
Terraform state, tunnel secrets, `.env.local`, or issue exports containing
operator notes.
