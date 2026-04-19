# Project Instructions for AI Agents

This file provides instructions and context for AI coding agents working on this project.

## Build & Test

_Add your build and test commands here_

```bash
# Example:
# npm install
# npm test
```

## Architecture Overview

_Add a brief overview of your project architecture_

## Conventions & Patterns

_Add your project-specific conventions here_

## External Imports (`imports/`)

Files in `imports/` are raw external sources (research reports, specs, PDFs) that inform the project. Rules:

- Every file in `imports/` **must have a date** in its frontmatter or as the first line: `> Source date: YYYY-MM-DD`
- Agents reading these files should treat content as frozen at that date; verify against current docs before acting on it
- When adding a new import, record the date it was written or retrieved

## Skills

Project-level skills (e.g. `/simplify`) are available in `.agents/`. Before invoking a skill, be aware that loading it adds significant context to the conversation window. Only invoke a skill when the task clearly matches its purpose — do not invoke skills speculatively or as a default step.
