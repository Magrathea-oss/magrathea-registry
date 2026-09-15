# AGENTS.md — Magrathea Registry repository policy

This file is the default repository policy artifact for the `bdd-java` workflow. It governs how requirements, behavior tests, and code are classified and produced in this project. It is concise and points to the authoritative specialist sources; it does not replace ARC42, ADRs, Gherkin, or dataset manifests.

## Workflow

The project follows the `bdd-java` workflow: Story BDD (Cucumber) for living-documentation requirements plus Spec BDD (javaspec) for focused pure-domain behavior. `AGENTS.md` is maintained by `bdd-java-planner`. The executable plan is the set of `.feature` files plus approved javaspec examples; there is no `PLAN.md`.

## Test classification (Story BDD vs Spec BDD)

Every behavior test is classified before implementation. **Direct hand-written JUnit behavior tests are forbidden.** JUnit Platform, Surefire, and runner annotations are execution infrastructure only.

- **Story BDD / Cucumber** when preserving the behavior as a readable executable scenario matters. Cucumber may document functional, non-functional, internal, operational, performance, security, resilience, consistency, and audit behavior. Top-level aliases: `Business Need` (motivation/outcome), `Ability` (capability), `Feature` (concrete functionality).
- **Spec BDD / javaspec** for focused pure-domain specifications: value objects, entities, aggregates, invariants, domain policies, domain errors, state transitions, and pure domain services. Javaspec must not replace Cucumber scenarios whose living-documentation value matters, and Cucumber must not be expanded into verbose domain unit scenarios.
- Do not duplicate the same test purpose across Cucumber and javaspec; they may validate different abstraction levels of one requirement.

## Cucumber living documentation and multi-runner rule

A `.feature` file is the single source of truth for a requirement. Do not duplicate feature text for different runners. Multiple validation modes reuse the same feature resource and differ only through step definitions, glue, runner configuration, tags, profiles, or validation adapters.

## Javaspec pure-domain specifications

`spec-driven` implements pure domain behavior one Java behavior slice at a time using javaspec red-green-refactor discipline:

1. one behavior; 2. one javaspec RED example; 3. meaningful failing verification; 4. smallest GREEN production change; 5. optional behavior-preserving refactor; 6. verification after each phase; 7. stop after the slice.

When a production subject and its specification are both absent, the slice must begin with `javaspec describe`; the production path must remain absent until `javaspec run --generate` creates it. Hand-created initial specs, production shells, and production types are invalid.

## Java version awareness

The target Java version governs domain modeling. On Java 21 projects, use records, sealed hierarchies, record/type patterns, pattern-matching `switch`, switch expressions, immutable collection factories, sequenced collections, generics, and other Java 21 constructs when they naturally express the approved domain semantics. Do not retain Java 8 idioms or force Java 21 syntax merely to diversify a dataset.

## Layer ownership

Bounded context names are project-specific; reason from module/layer patterns, not hardcoded names:

- `*-domain` pure domain behavior: `spec-driven` (javaspec).
- `*-repository-application` interfaces/ports: `story-driven` by default; `spec-driven` only when the port is itself part of the pure domain model.
- `*-application` use-case orchestration, `*-infrastructure` adapters, `*-adapter` behavior, handlers, routers, controllers, Cucumber runners, step definitions: `story-driven`.
- Maven project scaffolding and Docker packaging: `bdd-java-scaffolder`.

## Thin adapter rule

Adapters follow `extract -> delegate -> response`. Adapters must not contain domain rules, application orchestration, persistence, checksum/ETag computation, production in-memory state, bucket/object existence rules, multipart state machines, or cross-bounded-context translation outside explicit ACL/adapter modules.

## DDD classification and aggregate rules

Classify each proposed type as aggregate root, entity, value object, domain event, domain service, application service, immutable protocol document, projection, repository port, or infrastructure adapter. State identity, invariants, consistency boundary, and lifecycle before selecting Java syntax or a package. Aggregate roots normally use final classes with identity semantics, private construction, invariant-preserving behavior, and deterministic evolution. Records are the default for values, IDs, commands, events, snapshots, and projections, not aggregate roots; a record aggregate requires an explicit approved exception.

## Persistence-pattern distinctions

Classify persistence as current-state repository, aggregate event store, WAL/idempotency store, audit-evidence store, transactional outbox, immutable document store, or projection. These names are not interchangeable. Event sourcing requires a domain aggregate root, stable aggregate ID, pure decision/fold, per-aggregate ordered stream, monotonic version, expected-version/CAS append, immutable domain events, deterministic replay, typed concurrency failure, and rebuildable projections. An ADR or approved architecture decision is required before introducing event sourcing.

## Reactive cardinality and domain purity

Preserve natural reactive cardinality: `Mono<T>` for 0..1 and `Flux<T>` for 0..N. Both are Reactive Streams publishers. Production application chains may not call `block`, `blockLast`, `subscribe`, `Future.get`, or collect an unbounded stream; the runtime boundary subscribes. Domain source contains no Reactor/Spring type, byte arrays, buffers, filesystem/path API, serializer/parser, wire-format logic, cryptographic provider API, or ambient clock/random access.

## Replacement gate

Do not delete or weaken a behavior-backed implementation until its replacement passes the same semantic, crash, concurrency, corruption, capacity, and recovery matrix. Compile-only success is not replacement evidence.

## Anti-fake completion

Do not create fake functionality or overclaim support. A mapped route, handler method, DTO, enum, generated list, status-code-only smoke test, no-op implementation, hardcoded response, placeholder, or config-only persistence is not completion evidence. Use explicit status tags and wording: `@implemented-and-validated`, `@implemented-not-e2e-validated`, `@partial`, `@config-only`, `@placeholder`, `@absent`, `@not-implemented`.

## Documentation authority and structure

ARC42 is the primary documentation reference for this repository. Documentation is
written for human readers, in prose a person can follow, and uses technical
terminology that exists in established bibliographic references. Machine-dialect or
LLM-specific vocabulary, invented terminology, and machine-oriented phrasing are not
documentation.

- Content that cannot be introduced in an ARC42 chapter is introduced in an
  appropriate ARC42 appendix, and that appendix is entered in the ARC42 index.
  ARC42 already carries its index; every appendix and every document linked from a
  chapter is entered there.
- Content currently carried by a document outside ARC42 is written into the
  appropriate ARC42 chapter where such a section exists; an appendix is created
  only when no ARC42 chapter has a suitable section.
- Architecture Decision Records are linked documents: their bodies stay in
  `docs/adr/` and the ARC42 ADR index in chapter 9 links them.
- The C4Model parent document is the single Structurizr DSL `docs/c4/workspace.dsl`.
  The DSL already carries every projection, so PlantUML variants are not kept.
  Exported views are static SVG or PNG images produced with the Synapse Chart
  compiler (`synapse-chart build`, then `synapse-chart export`) and are linked from
  the appropriate ARC42 sections.
- A referenced document must live inside this repository, in the same commit as the
  document that references it. References to commits or hashes outside this
  repository are not allowed, except where the reference is a web link to material
  published online.
- Every reference to another document is a clickable link. A link is not verified
  with a SHA-256 digest or a commit reference; it is sufficient that the referenced
  document is in the same commit as the referencing parent document.
- Any document that diverges from these rules must be realigned before it is treated
  as documentation authority.

## Documentation gap reporting

Report missing documentation even when no current agent owns creating it. Use statuses: `actionable`, `blocked`, `missing-agent-capability`, `out-of-scope`, `stale`, `unknown`. ARC42 chapters and the Gherkin requirements appendix are owned by `arc42`; C4 diagrams by `arc42` through `c4model`; ADRs by `arc42` through `adr-writer`. Report each gap against its ARC42 chapter or appendix, never against a separate documentation root.

## Dataset provenance

The dataset trains javaspec behavior only. A numbered behavior episode must originate from a `spec-driven` javaspec pure-domain slice and be based on a directly captured raw event stream, not a reconstructed summary. Cucumber may be supplementary acceptance evidence but can never be the training episode's RED/GREEN source.
