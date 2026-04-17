# Makefile for TechPulse local development

.PHONY: infra dev pipeline clean

# Start infrastructure only (Postgres, Redis, Redpanda, Prometheus, Grafana)
infra:
	docker compose -f deploy/docker-compose.infra.yml up -d

# Start all services (infra + application services)
dev: infra
	docker compose -f deploy/docker-compose.yml up -d

# Run batch pipeline
pipeline:
	cd pipeline && uv run python -m techpulse.pipeline

# Stop everything
clean:
	docker compose -f deploy/docker-compose.yml down -v
	docker compose -f deploy/docker-compose.infra.yml down -v

# Build all Java modules
build:
	./gradlew build

# Run tests
test:
	./gradlew test

# Format code
fmt:
	./gradlew spotlessApply
