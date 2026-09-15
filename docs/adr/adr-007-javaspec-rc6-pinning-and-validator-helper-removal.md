# ADR 007 — One immutable JavaSpec version, and no validator copies in a consumer project

## Status

Accepted and applied (2026-08-29).

## Context

`magrathea-registry` is a Java 21 Spring Reactive, package-manager-agnostic registry whose
pure-domain slices run through the JavaSpec toolchain driven by the `bdd-java` workflow.
Two problems were found in that toolchain wiring:

* The `bin/javaspec` launcher hardcoded `1.0.0-RC4-dev-${develop_commit}`, so it resolved
  the moving JavaSpec develop HEAD instead of one immutable, published version.
* The parent POM pinned `javaspec.version=1.0.0-RC4-dev-195937f` and
  `javaspec.maven.version=1.0.0-RC4-dev-3799667`, mixing a development CLI with an older
  build plug-in.
* The project had accumulated workflow-pack-owned Python validation helpers that do not
  belong in a consuming Java project, because they are agent-contract and validator
  helpers owned by the workflow pack.

The JavaSpec skill mandates one immutable version published on Maven Central, used
consistently by core, plug-in and engine, and forbids mixing a development CLI with an
older build plug-in or silently substituting another release candidate.

## Decision

* `bin/javaspec` resolves the immutable `1.0.0-RC6`. The `JAVASPEC_JAR` and
  `JAVASPEC_VERSION` overrides stay available, and the case guard accepts only
  `1.0.0-RC6`.
* The parent POM sets both `javaspec.version` and `javaspec.maven.version` to `1.0.0-RC6`,
  so CLI and build plug-in come from the same published version.
* The workflow-pack-owned Python validation helpers are removed from
  `docs/dataset/validation/` (`assemble_episode.py`, `build_episode.py`, `build_0005.py`,
  `derive_0005_sft.py`, `hashcheck.py`, `run_agent_contracts.py`, `validate_schema.py`,
  `_measure.py`, `_probe.py`, `_trace.py`; 1135 lines across 10 files). Validation tooling
  is owned by the workflow pack, not by the project it validates.
* The `SnapshotVersion` and `NativePath` slices are re-run against `1.0.0-RC6` so their
  recorded fingerprints come from the current toolchain.

## Consequences

* Verified after the change: `mvn -q -pl registry-domain test-compile` GREEN,
  `mvn -q -pl registry-domain test` GREEN (`SnapshotVersionSpec` and `NativePathSpec`
  each one run, no failure), and `bin/javaspec --launcher-fingerprint` reports
  `javaspec.launcher.version=1.0.0-RC6`.
* The toolchain version is now an immutable, reproducible identity rather than a moving
  develop build.
* No project source or behavior depended on the removed scripts; they were validation
  tooling only. Removing them restores the boundary between the workflow pack and the
  consuming project.
