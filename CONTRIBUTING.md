# Contributing & Git Workflow

## Issue first

Every commit and pull request delivers exactly one GitHub issue. Before writing code, confirm the issue number; when
none exists, open one first (`gh issue create`, see `docs/agents/issue-tracker.md`) and work against it.

## Ticket-driven delivery

Every ticket is delivered as a single, self-contained pull request following these rules:

1. **One branch per ticket (`feat/<ticket-slug>`, `fix/<ticket-slug>` or `retro/<ticket-slug>`)**
   - Use `feat/<ticket-slug>` for feature tickets, `fix/<ticket-slug>` for bugfix tickets, and `retro/<ticket-slug>` for
     retrospective tickets, where `<ticket-slug>` is a concise kebab-case summary of the ticket title (for example,
     `feat/observed-app-create-order-endpoint`, `fix/mdc-cleanup-on-exception` or `retro/pr-32-learnings-and-workflow`).
   - Create the branch from an up-to-date `main` (or the open blocker branch) before the first commit.

2. **One commit per ticket (`feat: ...` / `fix: ...` / `retro: ...`)**
   - Keep the entire ticket implementation in a single commit on the ticket branch.
   - Format the commit subject line in lowercase Conventional Commits style: `feat: <lowercase summary>`,
     `fix: <lowercase summary>` or `retro: <lowercase summary>`. The optional commit body does not need to be lowercased.
   - When addressing code review feedback or follow-up changes, amend the existing commit (`git commit --amend`) or
     squash/rebase (`git rebase -i`) and force-push (`git push --force-with-lease`) rather than adding fixup commits.
   - Always keep the commit message up to date so it accurately reflects the latest changes in the commit.

3. **One pull request per ticket (including Stacked PRs)**
   - Open one pull request per ticket targeting `main` (when unblocked or blockers are already merged) or stacked on top
     of an open blocker branch.
   - **Using `gh stack` (installed GitHub CLI extension)**:
     - Initialize a stack from the base branch (`gh stack init`), add dependent ticket branches
       (`gh stack add <branch>`), push and create/update stacked PRs (`gh stack submit`), and rebase/sync the stack
       (`gh stack sync`).
   - **Using standard `gh pr`**:
     - Create a PR targeting `main` (`gh pr create --base main --head <branch>`) or targeting an open blocker branch
       (`gh pr create --base <blocker-branch> --head <branch>`).

4. **Issue linking & up-to-date PR descriptions**
   - Every PR description must link the ticket it resolves using `Closes #<ticket-number>` or
     `Resolves #<ticket-number>`.
   - Whenever the implementation or commit changes (for example, after review feedback), update the PR title and
     description (`gh pr edit <pr-number> --title "..." --body "..."`) so the PR description stays accurate and in sync
     with the code.

## Ticket lifecycle

Each stage ends when its completion criterion holds.

1. **Implement & publish** _(`/implement #<n>`)_: fetch the issue, create the ticket branch, build test-first (TDD),
   run the change-scoped verification gate (`make docs-build` for documentation or Markdown changes; `./gradlew check`
   for JVM code or build/CI dependencies; or both when changes span both), run the `code-review` skill and fix its
   findings, commit, push the branch, and open the PR (see _Ticket-driven delivery_ and the `pr` skill). Done when the
   verification gates pass and the PR is open and links the issue.
2. **Human review** _(human)_: the human leaves review comments on the PR.
3. **Respond to PR comments** _(`/respond-to-pr-comments`)_: run the `respond-to-pr-comments` skill to align on a fix
   plan in chat, amend and push the agreed fixes, verify via `make docs-build` and/or `./gradlew check`, and reply to
   and resolve each agreed review thread. Done when the remote PR is updated and every agreed thread is replied to and
   resolved.
4. Repeat from step 2 until the human merges.

## Retrospectives

A retro is a ticket like any other: open a `retro: ...` issue, work on a `retro/<slug>` branch, and deliver one
`retro: ...` commit through the same lifecycle. Besides adding or sharpening rules in `docs/agents/*`,
`CONTRIBUTING.md`, `CODING_STANDARDS.md`, `AGENTS.md`, or repository-owned skills
(`.agents/skills/respond-to-pr-comments/`—never modify external Matt Pocock skills under `.agents/skills/`), a retro
audits the whole codebase against every rule it touches and fixes each violation in the same commit; the PR description
lists every finding and its fix.

## Releasing

Releases are cut from `main` by pushing an annotated SemVer tag (`vX.Y.Z`), which triggers
`.github/workflows/release.yml` to validate, test, build multi-architecture container images, attest SLSA provenance,
and publish a GitHub Release.

### Human vs. AI agent boundaries

- **AI agents** may prepare version-bump PRs, verify version alignment across files, and run local verification gates
  (`make verify`, `make docs-build`).
- **Human maintainers only** create and push release tags (`v*`). Agents must never tag or push a release autonomously.

### 1. Pre-flight & version alignment

Before cutting `vX.Y.Z`, ensure `main` is up to date, CI is green on `main`, and the target version `X.Y.Z` is set
across the repository (either already bumped during milestone work or updated via a standard PR):

- **CI-enforced (validated by `release.yml`)**:
  - `build.gradle.kts` (`version = "X.Y.Z"`)
  - `docker-compose.yml` (`OBSERVE_IT_IMAGE_TAG:-X.Y.Z` image tags for all four services—`observed-app`,
    `traffic-generator`, `storefront`, `browser-traffic-generator`—and `OTEL_RESOURCE_ATTRIBUTES` `service.version`
    defaults)
- **Manually maintained**:
  - `e2e/src/test/kotlin/com/observeit/e2e/config/E2eConfig.kt` (fallback default version)
  - `docs/guides/observability-stack.md` (example version strings)

`storefront/package.json` and `browser-traffic-generator/package.json` stay at `0.0.0`; container builds read the
release version from `build.gradle.kts` (the root `Makefile` also passes it into the `storefront` build as
`VITE_APP_VERSION`).

### 2. Tag and push (human-only)

```bash
git checkout main
git pull --ff-only
git tag -a vX.Y.Z -m "Release vX.Y.Z"
git push origin vX.Y.Z
```

### 3. Automated release pipeline

Pushing `vX.Y.Z` runs `.github/workflows/release.yml` in four stages:

1. **Validate tag**: confirms SemVer format, ancestry on `origin/main`, and exact version match against
   `build.gradle.kts` and all four services in `docker-compose.yml`.
2. **Quality gates**: runs `./gradlew check`, `make storefront-check`, `make browser-traffic-check`, and
   `make docs-build`.
3. **Build & verify native images**: builds `linux/amd64` and `linux/arm64` images via `make build`, runs
   `docker compose up -d` and `make verify` on `amd64`, and pushes arch-specific tags to GHCR.
4. **Merge, attest & publish**: merges multi-arch OCI indexes (`X.Y.Z`, `latest`, `sha-<short>`), publishes signed SLSA
   build provenance attestations for all four images, and creates the GitHub Release with categorized notes configured
   in `.github/release.yml`.

### 4. Post-release verification & failure recovery

- Confirm the `Release` workflow run succeeded, the GitHub Release notes look accurate, and the multi-arch images and
  attestations are published in GHCR.
- If `release.yml` fails **before** publishing the GitHub Release or final GHCR tags, fix the issue on `main` via a PR,
  delete the failed tag locally and remotely (`git tag -d vX.Y.Z && git push origin :refs/tags/vX.Y.Z`), and re-tag the
  updated `main`.
- Never move or overwrite a tag for an already-published release; cut the next patch version (`vX.Y.(Z+1)`) instead.
