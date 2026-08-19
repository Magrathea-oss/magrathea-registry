@magrathea-registry @maven-snapshot
Feature: SNAPSHOT timestamped deployment with V-level metadata-as-commit

  Business Need:
  As a Maven client
  I want SNAPSHOT deployments staged and committed only by validated V-level metadata-as-commit
  So that stale BuildNumbers fail with 409 Conflict, identical redeployment is idempotent, and V-level metadata is served from per-GAV SnapshotState

  Rules:
  - A Timestamped Deployment of a SNAPSHOT is staged first and committed only when its V-level metadata is validated (metadata-as-commit).
  - A deployment with a stale BuildNumber is rejected with 409 Conflict against the per-GAV SnapshotState.
  - Re-deploying an identical SNAPSHOT at the current BuildNumber is idempotent.
  - V-level metadata is served from the per-GAV SnapshotState for the group, artifact, version (GAV).

  @functional-requirement @not-implemented @REQ-MVN-002
  Scenario: Stage and commit a Timestamped Deployment by validated V-level metadata-as-commit
    Given a publisher stages Timestamped Deployment "demo-app-1.0-SNAPSHOT" for GAV "org.example:demo-app:1.0-SNAPSHOT"
    When the publisher commits the deployment with V-level metadata
    Then the Registry validates the V-level metadata
    And the Registry commits the Timestamped Deployment only after validation
    And the deployment becomes visible at its Native Path

  @functional-requirement @not-implemented @REQ-MVN-002
  Scenario: Reject a stale BuildNumber deployment with 409
    Given the per-GAV SnapshotState for "org.example:demo-app:1.0-SNAPSHOT" is at BuildNumber 7
    And a publisher holds stale BuildNumber 6
    When the publisher deploys a SNAPSHOT with stale BuildNumber 6
    Then the Registry rejects the deployment with 409 Conflict
    And the SnapshotState remains at BuildNumber 7

  @functional-requirement @not-implemented @REQ-MVN-002
  Scenario: Identical repeated deployment is idempotent
    Given the per-GAV SnapshotState for "org.example:demo-app:1.0-SNAPSHOT" is at BuildNumber 7
    And a publisher repeats the identical deployment at BuildNumber 7
    When the publisher redeploys the identical SNAPSHOT
    Then the Registry accepts the deployment
    And the SnapshotState stays at BuildNumber 7 without conflict

  @functional-requirement @not-implemented @REQ-MVN-002
  Scenario: Serve V-level metadata from the per-GAV SnapshotState
    Given the Registry stores per-GAV SnapshotState for GAV "org.example:demo-app:1.0-SNAPSHOT"
    When a Maven client requests V-level metadata for the GAV
    Then the Registry serves the V-level metadata from the SnapshotState
    And the V-level metadata lists the current Timestamped Deployment and BuildNumber
