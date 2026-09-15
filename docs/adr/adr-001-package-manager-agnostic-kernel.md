# ADR 001 — Package-manager-agnostic kernel via signed YAML profiles

## Status

Accepted

## Context

The initial user intent for `magrathea-registry` requires a package-manager-agnostic
registry where the code never names any package manager (Maven, Docker, Git LFS).
Protocol behavior is carried by YAML profiles, structurally similar to `ds4-launcher`.
Bundled abstract profiles define behavior (`maven-hosted`, `maven-proxy`,
`maven-group`, `docker-hosted`, `docker-proxy`, `docker-group`); user-defined concrete
profiles are actual repository instances. The kernel itself must not branch on a
package-manager identifier.

Evidence: baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` (initial user intent,
constraint 5 "Profile model"), and `AGENTS.md` repository policy which treats profiles
and repository mounting as workflow-owned domain concerns.

## Decision

The Registry implements a single package-manager-agnostic kernel. The code never names
a package manager; protocol behavior is carried by YAML profiles:

- An **Abstract Profile** is a validated behavior bundle (e.g. hosted, proxy, group)
  and is never mounted as a Repository.
- A **Concrete Profile** is a repository instance: it selects bundled behavior and
  declares a Native Path.
- In the MVP, a Concrete Profile cannot add or replace protocol rules; it can only
  select and parameterize bundled behavior.
- Profile inheritance must be acyclic; a cycle is rejected at compilation.

This decision is recorded EARLY and its implementation is not yet complete; it is
carried by Gherkin requirement `REQ-PRO-001` (profile compilation).

## Consequences

- A single kernel serves all package managers; new formats are added as profiles
  without modifying kernel code.
- Protocol rules live in validated YAML profiles, so schema validation and profile
  compilation become first-class registry behavior.
- The kernel must reject mounting abstract behavior and enforce acyclic inheritance.
- Concrete profile parameterization is deliberately limited in the MVP to preserve
  kernel integrity.

## Alternatives Considered

- **Per-package-manager kernels** (one Maven, one Docker, one OCI kernel): rejected
  because it reintroduces package-manager names into the code and duplicates behavior.
- **Hardcoded protocol rules in code**: rejected because it violates the
  package-manager-agnostic intent and prevents new formats without code change.

## Evidence

- Baseline receipt `MAGRT-REG-BASELINE-V0.1-20260819` — initial user intent and
  constraint 5.
- `AGENTS.md` — repository policy on domain/behavior classification.
- link:../../features/profile-compilation.feature[profile-compilation.feature] — `REQ-PRO-001` scenarios
  (`@not-implemented`).

## Related Requirements

`REQ-PRO-001` — Profile compilation: abstract profiles validated, never mounted.

## Implementation Status

Planned / not-implemented. All `REQ-PRO-001` Gherkin scenarios are tagged
`@not-implemented`.
