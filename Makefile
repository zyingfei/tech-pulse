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
POSTGRES_USER ?= techpulse
POSTGRES_PASSWORD ?= techpulse
POSTGRES_DB ?= techpulse
POSTGRES_PORT := $(or $(PG_PORT),5432)
POSTGRES_TARGET_HOST := $(if $(filter localhost 127.0.0.1,$(TEST_ENV_HOST)),localhost,$(TEST_ENV_HOST))
SEED_DATABASE_URL := postgresql://$(POSTGRES_USER):$(POSTGRES_PASSWORD)@$(POSTGRES_TARGET_HOST):$(POSTGRES_PORT)/$(POSTGRES_DB)
LOCAL_FRONTEND_ORIGIN_PATTERNS := http://localhost:*,http://127.0.0.1:*
REMOTE_FRONTEND_ORIGIN_PATTERNS = http://$(TEST_ENV_HOST):*,$(LOCAL_FRONTEND_ORIGIN_PATTERNS)
UI_PREVIEW_GRAPHQL_ENDPOINT ?= $(if $(filter localhost 127.0.0.1,$(TEST_ENV_HOST)),http://localhost:8080/graphql,http://$(TEST_ENV_HOST):8080/graphql)
UI_PREVIEW_ALLOWED_ORIGIN_PATTERNS ?= $(if $(filter localhost 127.0.0.1,$(TEST_ENV_HOST)),$(LOCAL_FRONTEND_ORIGIN_PATTERNS),$(REMOTE_FRONTEND_ORIGIN_PATTERNS))

# Docker Context logic
ifeq ($(TEST_ENV_HOST), localhost)
    DC := docker compose
else
    DC := DOCKER_HOST="ssh://$(TEST_ENV_USER)@$(TEST_ENV_HOST)" docker compose
endif

.PHONY: help infra dev clean build test fmt pipeline seed-postgres load-postgres deploy smoke ui-preview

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

seed-postgres: ## Seed Postgres from Parquet snapshots on the active test host
	cd pipeline && DATABASE_URL="$${DATABASE_URL:-$(SEED_DATABASE_URL)}" uv run --frozen python src/load_postgres.py

load-postgres: seed-postgres ## Backwards-compatible alias for seeding Postgres on the active test host

deploy: ## Apply the K3s bootstrap manifests
	./scripts/deploy_k3s.sh

ui-preview: ## Start the browser-facing frontend preview on the active test host
	VITE_GRAPHQL_ENDPOINT="$(UI_PREVIEW_GRAPHQL_ENDPOINT)" TECHPULSE_FRONTEND_ALLOWED_ORIGIN_PATTERNS="$(UI_PREVIEW_ALLOWED_ORIGIN_PATTERNS)" $(DC) -f deploy/docker-compose.infra.yml -f deploy/docker-compose.yml --profile ui-preview up -d --build frontend-preview
