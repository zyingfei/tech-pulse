# Contributing to TechPulse

Thank you for considering contributing to TechPulse!

## Development Setup

### Prerequisites

- Java 21+ (recommend latest LTS or newer)
- Python 3.12+
- Docker & Docker Compose
- Node.js 20+ (for frontend)
- Gradle 8+ (wrapper included)

### Getting Started

1. Clone the repository
2. Start infrastructure: `make infra`
3. Build all services: `./gradlew build`
4. Start services: `make dev`

### Project Layout

- `techpulse-starter/` — Shared Spring Boot starter (modify for cross-cutting concerns)
- `proto/` — gRPC/Protobuf definitions (modify contract here, then regenerate)
- `services/` — Individual microservices
- `pipeline/` — Python ETL pipelines
- `frontend/` — Web UI
- `deploy/` — Docker Compose and Kubernetes manifests

### Code Style

- Java: Spotless with Google Java Format
- Python: Ruff
- Proto: buf lint

### Pull Request Process

1. Create a feature branch
2. Write tests for new functionality
3. Ensure `./gradlew build` passes
4. Update documentation if needed
5. Submit PR with clear description
