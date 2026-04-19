# Contract-First Development

TechPulse uses a contract-first approach so schema and IDL changes stay explicit, reviewable, and validated by generated code.

## Source Of Truth

| Surface | Authoritative Source | Generated Artifacts |
|---|---|---|
| Public discovery API | GraphQL SDL in `services/gateway/src/main/resources/schema/schema.graphqls` | DGS-generated Java types in `com.techpulse.gateway.generated.types` |
| Internal service APIs | Protobuf files in `proto/src/main/proto/` | Java stubs/messages from `:proto:generateProto` |
| Admin/control-plane REST APIs | OpenAPI-first when introduced | Generated server/client models and interfaces |
| Database schema | Flyway migrations owned by the service | Optional jOOQ later, only if it materially reduces hand-written SQL glue |

## Hard Rules

1. Do not hand-write duplicate DTOs, request/response wrappers, or schema mirrors when generated types already exist.
2. Registry-backed refs and version IDs remain authoritative. Do not replace them with product enums or hard-coded value sets.
3. GraphQL schema changes must be validated by generated-code compilation, not just SDL editing.
4. Proto changes must be validated by `:proto:generateProto` plus the normal build/test lifecycle.
5. Gateway stays orchestration-only. It may map between generated types and transport payloads, but it does not own business logic.
6. Internal service implementations must depend on generated proto messages and stubs, not handwritten gRPC DTOs.

## Validation Expectations

- If the public GraphQL schema changes, run the DGS generator and make sure the gateway compiles against the generated types.
- If a proto changes, run `./gradlew :proto:generateProto` and then the normal build/test flow.
- Contract changes should fail fast in CI if generated sources no longer match the checked-in schema or IDL.

## Notes

- No product enums: keep taxonomy, registry, and version identifiers as data.
- Keep hostnames, private IPs, and environment-specific endpoints out of source-controlled contract docs.
- Generated sources are build artifacts only; handwritten source remains the canonical repository content.
- If a generated API document such as `docs/api/public-graphql.md` conflicts with the authoritative schema/IDL source, update the authoritative source first and regenerate or rewrite the generated snapshot second.
- User behavior/event contracts must remain evolvable. Prefer registry refs, string event keys, schema versions, and payload envelopes over closed product enums.
