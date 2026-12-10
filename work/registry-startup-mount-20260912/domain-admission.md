# EARLY domain admission — REQ-PRO-002 / A4

**ADMITTED — application wiring only; not implementation completion.** Baseline: `/tmp/registry-integrity-20260912/initial-requirements.json` (`MAGRT-REG-STARTUP-MOUNT-20260912`). Reviewed revision: `a67e0b02fa0366e7506e8d9c5d262265c09ad362`; clean worktree.

**Established context/language.** The owning context is the package-manager-agnostic Registry; domain/application/bootstrap are layers, not distinct contexts. Mount attaches a compiled Concrete Profile under a globally unique Repository name. The current identity key is `Repository.id`, copied from `Profile.id`, not Native Path. Abstract Profiles remain unmounted. No naming or normalization policy changes.

| Current type | Classification, invariants and lifecycle |
|---|---|
| `Profile` | Immutable domain value, not aggregate. ID/kinds required; abstract forbids Native Path, concrete requires it. Validated before concrete compilation. |
| `Repository` | Immutable application compilation-result value, not aggregate/entity implementation. ID, kind, path and protocol required; proxy dependencies optional until mounting. Compilation is not mounting; ID identifies the mount. |
| `RepositoryMountService` | Stateful application service. One registry-wide name set is the uniqueness boundary; duplicates reject without replacement. Delegates proxy invariants to domain service `ProxyMountPolicy`. State lasts for the service instance. |
| `RepositoryRegistry` | Immutable runtime lookup projection keyed by ID, rebuilt at startup; currently overwrites duplicates during construction. Not aggregate or durable repository. |
| `BundledRepositoryComposer` | Startup composition adapter/orchestrator; currently bypasses mounting by passing compilation results directly to the lookup constructor. |

**Recommendation.** Use one shared mounting-service instance for the complete startup set. Mount every concrete result before exposing the lookup registry or logging successful mounting; leave abstracts unmounted. Propagate existing `DuplicateMountException` with the conflicting ID; failure exposes no usable registry. Preserve proxy-policy delegation. Do not copy uniqueness/proxy rules into bootstrap. Direction: classpath/parser → compilation → mounting → application lookup consumers. No cross-context ACL, new type, aggregate or syntax decision is needed; existing records remain values. This reconnects established behavior, not a new domain policy.

**Persistence: N/A.** No durable mechanism is proposed; the runtime projection is not a persistence store. No event sourcing, WAL, outbox, database or new dependency. No blocking human decision; group behavior, concurrent provisioning, compiler hardening and public bindings remain excluded.

**Sources reviewed** (repository-relative paths; brace groups identify individual files):
- `docs/baseline-v0.1-receipt.md`; `docs/arc42/12-glossary.adoc` §12.1; `features/repository-mounting.feature`; `docs/adr/{adr-001-package-manager-agnostic-kernel,adr-005-mvp-database-free}.md` (decisions, not stale status claims).
- `bootstrap-application/src/main/java/dev/magrathea/registry/bootstrap/{BundledRepositoryComposer,RegistryCompositionRoot}.java`.
- `registry-application/src/main/java/dev/magrathea/registry/application/{Repository,RepositoryRegistry,RepositoryMountService,DuplicateMountException,ProfileCompilationService}.java`.
- `registry-domain/src/main/java/dev/magrathea/registry/domain/{Profile,ProxyMountPolicy}.java`; `acceptance-tests/src/test/java/dev/magrathea/registry/acceptance/RepositoryMountingSteps.java:56-135`.
- `/tmp/magrathea-registry-audit-UoC2kL/AUDIT.md` A4; audit/parent-baseline hashes matched. RefactorKit confirmed the mounting-service definition.

**Wiki provenance.** Searched first; wiki tools/local wiki-named files unavailable. Reused glossary/baseline citations to Registry, Profile, Repository-Kind/Mount and `obs-2026-08-19-magrathea-registry-ubiquitous-language-glossary.md`, not independently retrieved pages. Access gap: **unknown**, non-blocking; no unknown term or external standard blocks this internal bugfix. **Wiki updates: none.**

**Next owner/slice.** Planner's remaining bounded EARLY gate → fresh `gherkin-writer` receipt → `story-driven`: one actual-bootstrap duplicate-name regression, meaningful RED before wiring changes. Reuse pinned Java 21 test-compile and 4-passed/2-skipped mounting evidence; not rerun here or treated as startup-fix proof. No JavaSpec subject, source, fixture or architecture-document changes.
