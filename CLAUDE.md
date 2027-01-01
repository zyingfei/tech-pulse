# Project Instructions for AI Agents

This file provides instructions and context for AI coding agents working on this project.
The bd source of truth lives in a separate private Dolt repository.

<!-- BEGIN BEADS INTEGRATION v:1 profile:minimal hash:ca08a54f -->
## Beads Issue Tracker

This project uses **bd (beads)** for issue tracking. Run `bd prime` to see full workflow context and commands.

### Quick Reference

```bash
bd ready              # Find available work
bd show <id>          # View issue details
bd update <id> --claim  # Claim work
bd close <id>         # Complete work
```

### Rules

- Use `bd` for ALL task tracking — do NOT use TodoWrite, TaskCreate, or markdown TODO lists
- Run `bd prime` for detailed command reference and session close protocol
- Use `bd remember` for persistent knowledge — do NOT use MEMORY.md files

## Session Completion

**When ending a work session**, you MUST complete ALL steps below. Work is NOT complete until `git push` succeeds.

**MANDATORY WORKFLOW:**

1. **File issues for remaining work** - Create issues for anything that needs follow-up
2. **Run quality gates** (if code changed) - Tests, linters, builds
3. **Update issue status** - Close finished work, update in-progress items
4. **PUSH TO REMOTE** - This is MANDATORY:
   ```bash
   git pull --rebase
   bd dolt push
   git push
   git status  # MUST show "up to date with origin"
   ```
5. **Clean up** - Clear stashes, prune remote branches
6. **Verify** - All changes committed AND pushed
7. **Hand off** - Provide context for next session

**CRITICAL RULES:**
- Work is NOT complete until `git push` succeeds
- NEVER stop before pushing - that leaves work stranded locally
- NEVER say "ready to push when you are" - YOU must push
- If push fails, resolve and retry until it succeeds
<!-- END BEADS INTEGRATION -->


## Beads Remote & Worktree Setup

The beads Dolt database is synced to a private Dolt repository.

```bash
# Remote is already configured — verify with:
bd dolt remote list          # → origin  git+https://github.com/<ORG>/<DOLT_REPO>.git

# Sync at session start/end:
bd dolt pull                 # pull latest from remote
bd dolt push                 # push local commits to remote
```

**`.beads/config.yaml`** (already set):
```yaml
sync.remote: "git+https://github.com/<ORG>/<DOLT_REPO>.git"
dolt.force_push: true        # allows push even when behind remote (safe for single-writer)
```

**Worktree notes:**
- Worktrees inside the repo work automatically — `bd` walks up the tree to find `.beads/`.
- Worktrees stored *outside* the repo root require: `export BEADS_DIR=/path/to/tech-pulse/.beads`
- The `dolt` CLI (`brew install dolt`) is needed for emergency recovery (e.g. `dolt push --force --data-dir .beads/embeddeddolt/tech_pulse origin main`).

## Build & Test

See `docs/testing.md` for the full methodology: four-tier progression
(unit → Mac compose → Mac pipeline → alpha), the disciplined eval loop
(locked test set, train/val iteration, shadow graduation gate), and
non-negotiables (never tune on test, root-cause over local patches,
no direct alpha DB writes).

Build and test locally first. Pull requests and branch pushes start no build on GitHub: `quality-gate.yml` runs once after a merge to `main`, or by hand with `gh workflow run quality-gate.yml --ref <branch>`. Do not wait for its checks before a merge, and give a new workflow no `pull_request` trigger.

Quick commands:

```bash
# Tier 1 — unit (always run before pushing)
cd pipeline && uv run pytest tests/ --ignore=tests/smoke_pipeline.py --ignore=tests/bdd -q
./gradlew :services:<name>:test
cd frontend && npm run build

# Tier 3 — alpha deploy (pre-merge only)
gh workflow run non-local-integration.yml --ref "$(git branch --show-current)" \
    -f deploy=true -f run_pipeline=true -f corpus_profile=homelab_full
```

## Architecture Overview

_Add a brief overview of your project architecture_

## Conventions & Patterns

### Cache discipline

Pipeline downloads (Wikidata SPARQL, HuggingFace datasets, GH Archive, deps.dev, SO Survey) happen *strictly once per source* across all execution contexts. See `docs/operations/shared-cache.md` for the full contract.

- Host path: `/var/cache/techpulse/`
- Single env var: `TECHPULSE_CACHE_ROOT` (plus `HF_HOME` pointing into it)
- Three contexts — manual SSH runs, GitHub runner jobs, K8s pipeline pods — all share the same tree
- Never hardcode `~/.cache/techpulse` or similar; read the env var

## External Imports (`imports/`)

Files in `imports/` are raw external sources (research reports, specs, PDFs) that inform the project. Rules:

- Every file in `imports/` **must have a date** in its frontmatter or as the first line: `> Source date: YYYY-MM-DD`
- Agents reading these files should treat content as frozen at that date; verify against current docs before acting on it
- When adding a new import, record the date it was written or retrieved

## Skills

Project-level skills (e.g. `/simplify`) are available in `.agents/`. Before invoking a skill, be aware that loading it adds significant context to the conversation window. Only invoke a skill when the task clearly matches its purpose — do not invoke skills speculatively or as a default step.
