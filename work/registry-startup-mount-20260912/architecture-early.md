# EARLY architecture admission — REQ-PRO-002 / audit A4

**Status: ADMITTED — application wiring direction only; not implementation completion.**
Baseline: `/tmp/registry-integrity-20260912/initial-requirements.json`
(`MAGRT-REG-STARTUP-MOUNT-20260912`). Reviewed revision: `a67e0b02fa0366e7506e8d9c5d262265c09ad362`;
clean worktree. Companion: `/tmp/registry-integrity-20260912/domain-admission.md`.

This is a bounded EARLY architecture gate for ONE startup duplicate-mount bugfix. It
validates the architectural direction only. **No production code, tests, ADR, C4 view,
README, or matrix changes are made here.** The user explicitly rejected a documentation
detour; this admission does not redesign profiles/bindings, does not change chapter 1
goals, and does not create a new architecture programme.

## 1. Context and audit finding

Audit A4 (`/tmp/magrathea-registry-audit-UoC2kL/AUDIT.md`, SHA-256
`3eb704094337dcef1a699de52b45401e10bd2a1bfddceb2bfa504fc4d8d04f0f`): production startup
bypasses the validated mount boundary and accepts duplicate repository identifiers. The
slice (`REQ-PRO-002`, `AC-STARTUP-01..04`) enforces duplicate Repository name rejection
through the canonical mount boundary during actual bootstrap, before a usable registry is
exposed.

## 2. Architecture question and admitted direction

**Question:** Should startup composition integrate the existing `RepositoryMountService`
into `BundledRepositoryComposer` / `RepositoryRegistry`, or copy uniqueness/proxy rules
into bootstrap or transport adapters?

**Admitted direction: integrate the existing `RepositoryMountService`. Do not copy
uniqueness or proxy rules into bootstrap.**

The uniqueness boundary already exists and is validated. `RepositoryMountService` is a
stateful application service holding one registry-wide name set as the uniqueness
boundary; it rejects duplicates without replacement and delegates proxy invariants to the
domain service `ProxyMountPolicy`. `RepositoryRegistry` is an immutable runtime lookup
projection keyed by ID, rebuilt at startup, and currently overwrites duplicates during
construction. `BundledRepositoryComposer` is the startup composition
adapter/orchestrator and currently bypasses mounting by passing compilation results
directly to the lookup constructor.

### 2.1 Integration approach (planned)

- Use **one shared mounting-service instance** for the complete startup set.
- Mount **every concrete compilation result** before exposing the lookup registry or
  logging successful mounting; leave **abstract profiles unmounted**.
- Propagate the existing `DuplicateMountException` with the conflicting ID; a
  duplicate-mount failure exposes **no usable registry** and fails startup fast.
- Preserve proxy-policy delegation (`ProxyMountPolicy`) unchanged.
- Do **not** introduce a second uniqueness/proxy boundary in bootstrap or transport
  adapters.

Direction: `classpath/parser -> compilation -> mounting -> application lookup consumers`.
No cross-context ACL, new type, aggregate, or syntax decision is needed; existing records
remain values. This reconnects established behavior, not a new domain policy.

## 3. Why this direction is architecturally correct

| Rationale | Evidence / constraint |
|---|---|
| Thin-adapter rule: bootstrap must not contain domain rules, orchestration, or persistence | Chapter 2 C4; AGENTS.md thin-adapter rule; domain-admission classification |
| Single canonical boundary, no competing duplicate-uniqueness logic | `RepositoryMountService` is the registry-wide uniqueness boundary; duplicating it in bootstrap creates drift and two sources of truth |
| Profile model preserved: abstracts unmounted, concretes mounted | Chapter 2 O1/O2; ADR 001 |
| No new decision required | ADR 001 (package-manager-agnostic kernel) and ADR 005 (database-free) already cover the profile model and store semantics; the mount boundary is established behavior, not a new decision |
| No new persistence pattern or dependency | Domain-admission: persistence N/A; runtime projection is not a persistence store |
| Reactive cardinality preserved; startup-boundary waiting is not request-chain blocking | Chapter 2 T1; the runtime/startup boundary is where `subscribe`/blocking is permitted |

No new ADR is required (this reconnects an existing boundary). No new C4 view is required
(existing C2 containers `bootstrap-application` -> `registry-application` ->
`registry-domain` already cover the wiring; a startup runtime view would be a new C4
view and is deferred). No README/matrix rewrite is made.

## 4. Status discipline

- This direction is **planned / needs-review** — architectural intent, not implementation.
- **No startup validation is claimed before RED/GREEN.** The baseline evidence
  (`test-compile` exit 0; `RepositoryMountingCucumberIT` 4 passed / 2 skipped) is
  pre-existing evidence for the mounting service and is **not** proof of the startup
  duplicate-mount fix. `AC-STARTUP-04` requires a fresh Cucumber regression that executes
  the real bootstrap/configuration path, fails meaningfully before the production change,
  and passes afterward; a service-only assertion, mapped route, status-only smoke test, or
  audit script alone does not close the slice.
- Post-slice status integration (appendix REQ-PRO-002 status, README headline if needed)
  follows **actual implementation** and is deferred to the LATE phase.

## 5. Constraints satisfied (no new ones)

Existing active constraints apply unchanged: Java 21 + existing Maven conventions; no
hand-written JUnit behavior tests; preserve reactive cardinality and domain purity;
no new protocol controllers or technology-specific branches; no database, new persistence
pattern, or new dependency; preserve existing tests and assertions; fresh hash-bound
Gherkin receipt, effective-glue inventory, and meaningful RED before production edits;
separate independent requirements-quality-reviewer PASS required for closure; do not
bypass any runtime tool guard.

## 6. Documentation gaps — deferred (not expanded)

- **Appendix REQ-PRO-002 declared/observed status** — deferred to LATE phase after the
  startup regression and production change; not updated now (no startup validation exists
  yet).
- **README headline status** — unchanged now; only updated LATE if the headline status
  changes.
- **Startup runtime view (chapter 6)** — no startup runtime view exists; adding one would
  be a new C4 view, deferred until implementation evidence exists.
- **Chapter 12 glossary** — no new term is introduced by this slice; `BundledRepositoryComposer`
  is already recorded. No glossary change now.
- **Chapter 1 goals** — unchanged; explicitly excluded by the user.

## 7. Next owner / slice

Planner's remaining bounded EARLY gate -> fresh `gherkin-writer` receipt -> `story-driven`:
one actual-bootstrap duplicate-name regression, meaningful RED before wiring changes.
Reuse pinned Java 21 test-compile and 4-passed/2-skipped mounting evidence; not rerun here
or treated as startup-fix proof. No JavaSpec subject, source, fixture, or
architecture-document changes in this slice.
