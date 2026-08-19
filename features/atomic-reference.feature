@magrathea-registry @atomic-reference
Feature: Atomic reference publication with conditional revision updates

  Business Need:
  As a Registry
  I want References to become visible only at atomic Publication and conditional updates to be single-writer safe
  So that stale Revision publications fail with 409 Conflict and identical re-publication is idempotent

  Rules:
  - A Reference binds a Native Path to a Blob Digest.
  - A pending Reference is invisible until atomic Publication.
  - Publication is conditional on the current Revision of the Reference.
  - A publication against a stale Revision is rejected with 409 Conflict.
  - Re-publishing identical content at the current Revision is idempotent.

  @functional-requirement @not-implemented @REQ-REF-001
  Scenario: A pending Reference is invisible until publication
    Given a pending Reference binds Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.pom" to Digest "sha256:aaaa...bbbb"
    And the Reference has not been published
    When a reader requests the pending Reference
    Then the reader receives no content at the Native Path
    And the pending Reference is not visible

  @functional-requirement @not-implemented @REQ-REF-001
  Scenario: Atomic Publication makes the Reference visible
    Given a pending Reference binds Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.pom" to Digest "sha256:aaaa...bbbb"
    When the publisher atomically publishes the Reference
    Then the Reference becomes visible at the Native Path
    And a reader resolves the Native Path to Blob Digest "sha256:aaaa...bbbb"

  @functional-requirement @not-implemented @REQ-REF-001
  Scenario: Reject a stale Revision publication with 409
    Given the Reference at Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.pom" is at Revision 3
    And a publisher holds stale Revision 2
    When the publisher attempts to publish against stale Revision 2
    Then the Registry rejects publication with 409 Conflict
    And the Reference remains at Revision 3

  @functional-requirement @not-implemented @REQ-REF-001
  Scenario: Identical re-publication is idempotent
    Given the Reference at Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.pom" is at Revision 3
    And a publisher re-publishes the identical Digest at current Revision 3
    When the publisher publishes the identical content
    Then the Registry accepts the publication
    And the Reference stays at Revision 3 without conflict
