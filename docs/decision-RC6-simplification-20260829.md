# Decision — javaspec RC6 and project simplification (2026-08-29)

Status: applied. Owner: bdd-java-planner.

## Context

The Magrathea Registry is a Java 21 Spring Reactive package-manager-agnostic registry. The
`bdd-java` workflow drove it, but the javaspec wiring drifted onto obsolete RC4-dev develop
builds and the project accumulated workflow-pack-owned Python validation helpers that do not
belong in a consumer Java project.

## Root cause

- The `bin/javaspec` launcher hardcoded `1.0.0-RC4-dev-${develop_commit}`, resolving the
  moving JavaSpec develop HEAD instead of one immutable Maven Central version.
- The parent pom pinned `javaspec.version=1.0.0-RC4-dev-195937f` and
  `javaspec.maven.version=1.0.0-RC4-dev-3799667`, mixing a development CLI with an older
  build plugin.
- The javaspec skill (skills/javaspec/SKILL.md in the JavaSpec repo) mandates ONE immutable
  Maven Central version consistently across core, plugin, and engine, and forbids mixing a
  development CLI with an older build plugin or silently substituting another RC.

## Fix applied

- `bin/javaspec` now resolves the immutable `1.0.0-RC6` (JAVASPEC_JAR / JAVASPEC_VERSION
  overrides retained; the case guard accepts only `1.0.0-RC6`).
- Parent pom: `javaspec.version` and `javaspec.maven.version` both set to `1.0.0-RC6`.
- Verified: `mvn -q -pl registry-domain test-compile` GREEN, `mvn -q -pl registry-domain
  test` GREEN (SnapshotVersionSpec and NativePathSpec each 1 run, 0 failures), and
  `../bin/javaspec --launcher-fingerprint` reports `javaspec.launcher.version=1.0.0-RC6`
  (jar javaspec-1.0.0-RC6.jar, sha256 3b19c60827779a0bbf534ee71918997e24f285d87a62da58213eaf2ef266d489).

## Simplification

- Removed workflow-pack-owned Python validation helpers from `docs/dataset/validation/`
  (assemble_episode.py, build_episode.py, build_0005.py, derive_0005_sft.py, hashcheck.py,
  run_agent_contracts.py, validate_schema.py, _measure.py, _probe.py, _trace.py — 1135
  lines). These are agent-contract/validator helpers owned by the workflow pack; consuming
  projects must not carry validator copies.
- The SnapshotVersion and NativePath javaspec slices were originally captured against
  obsolete RC4-dev javaspec. They are re-run against RC6 so the dataset episodes carry a
  real, current javaspec fingerprint.

## Evidence before removal

The removed Python scripts were located under `docs/dataset/validation/` in the
registry-slice-002 worktree. They were dataset-validation helpers emitted by the
dataset-writer agent. Total 1135 lines across 10 files. No project source or behavior
depended on them; they were validation tooling only.
