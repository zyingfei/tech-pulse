# Admin Control API Specification

> **Source date:** 2026-04-19
> **Status:** Draft
> **Format:** OpenAPI 3.0.3

This document defines the REST API for the TechPulse Control Plane. It is used for governing entity snapshots, feature snapshots, model promote/rollback, and pipeline orchestration.

```yaml
openapi: 3.0.3
info:
  title: TechPulse Admin Control API
  description: |
    Governance and Orchestration API for the TechPulse platform.
    This API manages the lifecycle of data artifacts, models, and ranking policies.
  version: 1.0.0
servers:
  - url: /internal/admin
    description: Internal Admin Base URL

security:
  - internalBearerAuth: []

tags:
  - name: Pipeline
    description: Source run and artifact tracking
  - name: Governance
    description: Snapshot and model lifecycle management
  - name: Orchestration
    description: Triggering and monitoring background jobs
  - name: Registry
    description: Taxonomy and runtime configuration

paths:
  /source-runs:
    post:
      operationId: registerSourceRun
      tags: [Pipeline]
      summary: Register a new source pipeline run
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/SourceRunRequest'
      responses:
        '201':
          description: Created
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/SourceRunResponse'

  /source-runs/{sourceRunId}:
    get:
      operationId: getSourceRun
      tags: [Pipeline]
      summary: Get details of a specific source run
      parameters:
        - name: sourceRunId
          in: path
          required: true
          schema:
            type: string
      responses:
        '200':
          description: OK
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/SourceRunResponse'

  /source-runs/{sourceRunId}/artifacts:
    get:
      operationId: listSourceRunArtifacts
      tags: [Pipeline]
      summary: List artifacts produced by a specific source run
      parameters:
        - name: sourceRunId
          in: path
          required: true
          schema:
            type: string
      responses:
        '200':
          description: OK
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: '#/components/schemas/Artifact'

  /artifacts:
    post:
      operationId: registerArtifact
      tags: [Pipeline]
      summary: Register a new data artifact
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/Artifact'
      responses:
        '201':
          description: Registered
          content:
            application/json:
              schema:
                type: object
                properties:
                  artifactId:
                    type: string

  /entity-snapshots:
    post:
      operationId: createEntitySnapshot
      tags: [Governance]
      summary: Publish a new canonical entity snapshot from a source run
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              properties:
                sourceRunId:
                  type: string
                notes:
                  type: string
      responses:
        '201':
          description: Published
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/SnapshotResponse'

  /entity-snapshots/active:
    get:
      operationId: getActiveEntitySnapshot
      tags: [Governance]
      summary: Get the current active entity snapshot version
      responses:
        '200':
          description: OK
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/SnapshotResponse'

  /feature-snapshots:
    post:
      operationId: createFeatureSnapshot
      tags: [Governance]
      summary: Publish a new feature snapshot
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              properties:
                sourceRunId:
                  type: string
                featureSchemaVersion:
                  type: string
      responses:
        '201':
          description: Published
          content:
            application/json:
              schema:
                type: object
                properties:
                  snapshotVersion:
                    type: string

  /feature-snapshots/active:
    get:
      operationId: getActiveFeatureSnapshot
      tags: [Governance]
      summary: Get current active feature snapshot
      responses:
        '200':
          description: OK

  /search-index-builds:
    post:
      operationId: triggerReindex
      tags: [Orchestration]
      summary: Trigger a search index rebuild
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              properties:
                entitySnapshotVersion:
                  type: string
      responses:
        '202':
          description: Accepted
          content:
            application/json:
              schema:
                type: object
                properties:
                  buildId:
                    type: string

  /search-index-builds/{buildId}/promote:
    post:
      operationId: promoteSearchIndex
      tags: [Orchestration]
      summary: Promote a build to active search index
      parameters:
        - name: buildId
          in: path
          required: true
          schema:
            type: string
      responses:
        '204':
          description: Promoted

  /models:
    post:
      operationId: registerModel
      tags: [Governance]
      summary: Register a new model artifact
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/ModelRegistration'
      responses:
        '201':
          description: Registered
          content:
            application/json:
              schema:
                type: object
                properties:
                  modelId:
                    type: string

  /models/active:
    get:
      operationId: getActiveModel
      tags: [Governance]
      summary: Get the current active model
      responses:
        '200':
          description: OK

  /models/{modelId}/promote:
    post:
      operationId: promoteModel
      tags: [Governance]
      summary: Promote model to production
      parameters:
        - name: modelId
          in: path
          required: true
          schema:
            type: string
      responses:
        '204':
          description: Promoted

  /models/{modelId}/rollback:
    post:
      operationId: rollbackModel
      tags: [Governance]
      summary: Roll back to previous model version
      parameters:
        - name: modelId
          in: path
          required: true
          schema:
            type: string
      responses:
        '204':
          description: Rolled back

  /ranking-policies:
    post:
      operationId: createRankingPolicy
      tags: [Governance]
      summary: Publish a new ranking policy
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/RankingPolicy'
      responses:
        '201':
          description: Published
          content:
            application/json:
              schema:
                type: object
                properties:
                  policyId:
                    type: string

  /ranking-policies/active:
    get:
      operationId: getActiveRankingPolicy
      tags: [Governance]
      summary: Get the current active ranking policy
      responses:
        '200':
          description: OK

  /ranking-policies/{policyId}/activate:
    post:
      operationId: activateRankingPolicy
      tags: [Governance]
      summary: Activate a ranking policy globally
      parameters:
        - name: policyId
          in: path
          required: true
          schema:
            type: string
      responses:
        '204':
          description: Activated

  /pipelines/{pipelineName}/runs:
    post:
      operationId: runPipeline
      tags: [Orchestration]
      summary: Trigger a named pipeline run
      parameters:
        - name: pipelineName
          in: path
          required: true
          schema:
            type: string
      responses:
        '202':
          description: Accepted
          content:
            application/json:
              schema:
                type: object
                properties:
                  runId:
                    type: string

  /pipelines/runs/{runId}:
    get:
      operationId: getPipelineRunStatus
      tags: [Orchestration]
      summary: Get pipeline run status
      parameters:
        - name: runId
          in: path
          required: true
          schema:
            type: string
      responses:
        '200':
          description: OK
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/JobStatus'

  /backfills:
    post:
      operationId: triggerBackfill
      tags: [Orchestration]
      summary: Trigger a historical data backfill
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/BackfillRequest'
      responses:
        '202':
          description: Accepted
          content:
            application/json:
              schema:
                type: object
                properties:
                  backfillId:
                    type: string

  /taxonomy-terms:
    get:
      operationId: listTaxonomyTerms
      tags: [Registry]
      summary: List all taxonomy terms
      responses:
        '200':
          description: OK
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: '#/components/schemas/TaxonomyTerm'
    post:
      operationId: createTaxonomyTerm
      tags: [Registry]
      summary: Create or update a taxonomy term
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/TaxonomyTerm'
      responses:
        '201':
          description: Created
          content:
            application/json:
              schema:
                type: object
                properties:
                  termKey:
                    type: string

  /runtime-configs:
    post:
      operationId: publishRuntimeConfig
      tags: [Registry]
      summary: Publish new runtime configuration
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              additionalProperties: true
      responses:
        '201':
          description: Published
          content:
            application/json:
              schema:
                type: object
                properties:
                  configVersion:
                    type: string

  /runtime-configs/active:
    get:
      operationId: getActiveRuntimeConfig
      tags: [Registry]
      summary: Get current active runtime configuration
      responses:
        '200':
          description: OK

  /quality-gates/validate:
    post:
      operationId: runQualityGate
      tags: [Orchestration]
      summary: Run quality gate validation for a given snapshot
      requestBody:
        required: true
        content:
          application/json:
            schema:
              type: object
              properties:
                snapshotVersion:
                  type: string
                ruleset:
                  type: string
      responses:
        '200':
          description: Validation Results
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/QualityGateResult'

components:
  securitySchemes:
    internalBearerAuth:
      type: http
      scheme: bearer
      bearerFormat: JWT

  schemas:
    SourceRunRequest:
      type: object
      required: [source, ingestionVersion]
      properties:
        source:
          type: string
          example: github
        ingestionVersion:
          type: string
          example: ingest_github_v1
        startedAt:
          type: string
          format: date-time
        notes:
          type: string

    SourceRunResponse:
      type: object
      properties:
        sourceRunId:
          type: string
        status:
          type: string
          enum: [REGISTERED, RUNNING, COMPLETED, FAILED]
        startedAt:
          type: string
          format: date-time
        source:
          type: string

    Artifact:
      type: object
      required: [sourceRunId, layer, source, uri, format, ingestionVersion]
      properties:
        artifactId:
          type: string
        sourceRunId:
          type: string
        layer:
          type: string
          enum: [raw, curated, serving]
        source:
          type: string
        sourceUri:
          type: string
        uri:
          type: string
        format:
          type: string
          enum: [jsonl, parquet, csv]
        rowCount:
          type: integer
        checksum:
          type: string
        ingestionVersion:
          type: string
        createdAt:
          type: string
          format: date-time

    SnapshotResponse:
      type: object
      properties:
        snapshotVersion:
          type: string
        status:
          type: string
        publishedAt:
          type: string
          format: date-time

    ModelRegistration:
      type: object
      required: [modelType, artifactUri, featureSchemaVersion]
      properties:
        modelType:
          type: string
          example: xgboost_ranker
        artifactUri:
          type: string
        featureSchemaVersion:
          type: string
        offlineMetrics:
          type: object
          additionalProperties:
            type: number

    RankingPolicy:
      type: object
      required: [policyName, weights]
      properties:
        policyName:
          type: string
        weights:
          type: object
          additionalProperties:
            type: number

    JobStatus:
      type: object
      properties:
        status:
          type: string
          enum: [QUEUED, RUNNING, SUCCEEDED, FAILED]
        progress:
          type: number
        error:
          type: string

    BackfillRequest:
      type: object
      required: [job, from, to]
      properties:
        job:
          type: string
        from:
          type: string
          format: date-time
        to:
          type: string
          format: date-time

    TaxonomyTerm:
      type: object
      required: [termKey]
      properties:
        termKey:
          type: string
        displayName:
          type: string
        description:
          type: string
        metadata:
          type: object

    QualityGateResult:
      type: object
      properties:
        passed:
          type: boolean
        score:
          type: number
        violations:
          type: array
          items:
            type: string
```
