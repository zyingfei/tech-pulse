# ====================================================================================
# TechPulse Hybrid Makefile Strategy
# ====================================================================================

# Automatically include the local .env file if it exists, otherwise ignore gracefully.
ifneq (,$(wildcard ./.env))
    include .env
    export
endif

# Fallback defaults in case .env doesn't define them
TEST_ENV_USER ?= ubuntu
TEST_ENV_HOST ?= localhost

# Docker Context logic
ifeq ($(TEST_ENV_HOST), localhost)
    DC := docker compose
else
    DC := DOCKER_HOST="ssh://$(TEST_ENV_USER)@$(TEST_ENV_HOST)" docker compose
endif

.PHONY: help infra dev clean build test fmt pipeline seed-postgres load-postgres deploy smoke

help: ## Show this help message
	@echo "TechPulse Make Commands"
	@echo "======================="
	@echo "Active Target Host : $(TEST_ENV_HOST)"
	@echo "Active Target User : $(TEST_ENV_USER)"
	@echo "Docker Exec Context: $(DC)"
	@echo ""
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "\033[36m%-20s\033[0m %s\n", $$1, $$2}'

infra: ## Start infrastructure only (Postgres, Redis, Redpanda, Meilisearch, etc)
	$(DC) -f deploy/docker-compose.infra.yml up -d

dev: infra ## Start all services (infra + application services)
	$(DC) -f deploy/docker-compose.infra.yml -f deploy/docker-compose.yml up -d --build

smoke: ## Run compose smoke checks
	./scripts/smoke_compose.sh

clean: ## Stop everything and remove volumes
	$(DC) -f deploy/docker-compose.yml down -v
	$(DC) -f deploy/docker-compose.infra.yml down -v

# ====================================================================================
# Local Workflow
# ====================================================================================

build: ## Build all Java modules locally
	./gradlew assemble

test: ## Run local tests
	./gradlew test

fmt: ## Format codebase
	./gradlew spotlessApply

pipeline: ## Run the batch ETL pipeline
	./scripts/run_pipeline.sh

seed-postgres: ## Seed local Postgres from Parquet snapshots
	cd pipeline && uv run --frozen python src/load_postgres.py

load-postgres: seed-postgres ## Backwards-compatible alias for seeding local Postgres

deploy: ## Apply the K3s bootstrap manifests
	./scripts/deploy_k3s.sh
