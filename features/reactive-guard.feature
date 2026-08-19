@magrathea-registry @reactive-guard
Feature: Reactive non-blocking architecture guard

  Business Need:
  As an architect
  I want a guard that production packages never block and backend adapters bridge asynchronous I/O without get or join
  So that the flow stays non-blocking end-to-end

  Rules:
  - Production application packages must not call block, blockLast, subscribe, Future.get, or collect an unbounded stream.
  - subscribe() is reserved to the runtime boundary.
  - Backend adapters perform asynchronous I/O and bridge to the application without get, join, block, or blockLast.
  - Natural cardinality is preserved: Mono for 0..1 and Flux for 0..N.

  @non-functional-requirement @not-implemented @REQ-ARCH-001
  Scenario: Production application chains never block
    Given the production packages of the Registry
    When an auditor scans the production application chains
    Then no production package calls block, blockLast, subscribe, or Future.get
    And no production chain collects an unbounded stream
    And subscribe appears only at the runtime boundary

  @non-functional-requirement @not-implemented @REQ-ARCH-001
  Scenario: Backend adapters bridge asynchronous I/O without get or join
    Given a backend adapter performs asynchronous I/O
    When the adapter bridges the I/O result to the application
    Then the adapter does not call get, join, block, or blockLast
    And the adapter preserves natural cardinality (Mono for 0..1, Flux for 0..N)
