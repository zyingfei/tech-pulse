# ADR: What "Netflix stack" means for TechPulse (and what it doesn't)

- **Status:** accepted
- **Date:** 2026-04-23
- **Context:** during alpha security planning there was ambiguity about whether "Netflix-native" implied adopting Spring Cloud Netflix OSS components (Zuul / Ribbon / Hystrix / Eureka). Ambiguity here could push us into legacy infra that's in maintenance mode upstream and redundant with what we already have.

## Decision

TechPulse uses **Netflix DGS** as the GraphQL gateway framework. TechPulse does **not** adopt the legacy Spring Cloud Netflix OSS stack for service discovery, gateway routing, load balancing, or circuit breaking.

| Concern                | Choice                                     | What we do **not** use                |
|------------------------|--------------------------------------------|---------------------------------------|
| GraphQL at the gateway | Netflix DGS 9.2.2 (schema-first, codegen)  | Spring GraphQL, Apollo Server         |
| Service discovery      | Kubernetes DNS                             | Eureka                                |
| Client-side LB         | gRPC target + DNS                          | Ribbon                                |
| Circuit breaking       | Resilience4j (already in `techpulse-starter`) | Hystrix (in maintenance mode)       |
| Edge routing           | Cloudflare Tunnel + gateway                | Zuul                                  |
| Gateway auth           | Spring Security `oauth2-resource-server`   | Custom `OncePerRequestFilter` stack   |

## Why

- **Netflix DGS is actively maintained by Netflix and is the GraphQL layer they ship today.** We already use it. Keep going.
- **Spring Cloud Netflix OSS is effectively legacy.** Spring's own project page lists it as Eureka-focused now; Hystrix is explicitly in maintenance mode with Resilience4j recommended as its replacement.
- **Kubernetes gives us service discovery and load balancing for free.** We run a k3s alpha. Adding Eureka would replicate what the cluster already does, plus carry a stateful registry we'd then have to operate.
- **Resilience4j is already in `techpulse-starter`** and is the modern Spring-recommended replacement for Hystrix.
- **Spring Security is first-class in Spring Boot 3.** A hand-rolled `OncePerRequestFilter` for JWT validation would reinvent `oauth2-resource-server`, fail integration with DGS `@Secured`, and make testing harder (no `@WithMockUser`, no `SecurityMockMvcConfigurers`).

## Alternatives considered

- **Adopt Eureka for service discovery.** Rejected — k3s + K8s DNS is sufficient for alpha; no evidence the scale requires it; adds a stateful component to operate.
- **Adopt Spring Cloud Gateway in front of services.** Rejected — Cloudflare Tunnel + the existing gateway is the chosen edge; Spring Cloud Gateway would be a third layer to reason about.
- **Hand-rolled `CloudflareAccessAuthenticationFilter` custom security stack.** Rejected — see "Why" above.

## Consequences

**Positive:**
- Smaller infra surface. Fewer stateful services to run.
- DGS stays our GraphQL boundary; `@Secured` + custom data-fetcher context compose naturally with Spring Security.
- Our alpha stays close to the runtime stack that's actively maintained (Spring Boot 3.4, Spring Security 6, DGS 9, Resilience4j) rather than dragging in components that are in maintenance.

**Negative:**
- If a future need for fine-grained client-side LB or active-health-checking arises, we revisit this rather than getting it "for free" from Ribbon — but that problem is a long way off.

## References

- Netflix DGS docs: https://netflix.github.io/dgs/
- Spring Cloud Netflix project page: https://spring.io/projects/spring-cloud-netflix
- Spring Cloud Hoxton docs (Hystrix deprecation note): https://docs.spring.io/spring-cloud/docs/Hoxton.x-SNAPSHOT/reference/htmlsingle/
- Resilience4j + Spring Cloud CircuitBreaker: https://resilience4j.readme.io/docs/getting-started-3
