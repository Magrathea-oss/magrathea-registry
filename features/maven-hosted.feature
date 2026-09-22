@magrathea-registry @maven-hosted
Feature: Hosted Maven release artifact storage by Native Path

  Business Need:
  As a Maven client
  I want release artifacts stored and read by Native Path
  So that checksum sidecars and artifact-level metadata are generated from the Registry-computed Digest

  Rules:
  - A release artifact is stored as an immutable Blob under its Native Path in a hosted Repository.
  - Reading an artifact returns the Blob addressed by its Native Path.
  - A checksum sidecar is generated from the Registry-computed Digest and never trusts a client-supplied value.
  - Artifact-level metadata (A-level metadata) is generated deterministically and served alongside the artifact.
  - A byte range of a hosted artifact is served with 206 partial content and the exact requested bytes, so a client can resume a partially transferred download without the Registry holding the whole content in memory.
  - A byte range that cannot be satisfied answers 416 with the total stored length, and a malformed byte range is ignored in favour of the whole artifact.
  - A checksum sidecar and artifact-level metadata are small documents and are served in full; a byte range against them is answered with the whole document.

  @functional-requirement @implemented-and-validated @REQ-MVN-001
  Scenario: Upload a release artifact by Native Path
    Given a publisher uploads release artifact "demo-app-1.0.0.jar" to Repository "team-releases"
    And the artifact Native Path is "org/example/demo-app/1.0.0/demo-app-1.0.0.jar"
    When the Registry stores the artifact
    Then the Registry stores an immutable Blob at the Native Path
    And the Registry computes the Digest of the artifact
    And the artifact is readable at the Native Path

  @functional-requirement @implemented-and-validated @REQ-MVN-001
  Scenario: Read a release artifact by Native Path
    Given Repository "team-releases" stores Blob "sha256:aaaa...bbbb" at Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.jar"
    When a Maven client requests the artifact at the Native Path
    Then the Registry returns the stored artifact bytes
    And the Registry resolves the Native Path to its Digest

  @functional-requirement @partial @REQ-MVN-001
  Scenario: Resume a hosted artifact download by byte range
    Given Repository "team-releases" publishes the artifact "org/example/demo-app/2.0.0/demo-app-2.0.0.jar" of 4096 bytes over HTTP
    When a Maven client resumes that artifact download from byte 1000
    Then the hosted artifact route answers 206 with the range bytes 1000-4095 of 4096
    And the hosted artifact route serves the resumed bytes unchanged
    And a Maven client requests a bounded range of that artifact from byte 100 to byte 199
    And the hosted artifact route answers 206 with the range bytes 100-199 of 4096
    And the hosted artifact route serves the bounded bytes unchanged
    And a Maven client requests the last 16 bytes of that artifact
    And the hosted artifact route answers 206 with the range bytes 4080-4095 of 4096
    And a Maven client requests that artifact from byte 5000
    And the hosted artifact route answers 416 with the total stored length
    And a Maven client requests that artifact without a byte range
    And the hosted artifact route serves the whole artifact with 200 and its exact length
    And the Registry serves the checksum sidecar in full with 200 when a byte range is requested

  @functional-requirement @implemented-and-validated @REQ-MVN-001
  Scenario: Generate a checksum sidecar from the Registry-computed Digest
    Given Repository "team-releases" stores release artifact "demo-app-1.0.0.jar"
    And the Registry computed Digest "sha256:aaaa...bbbb" for the artifact
    When a Maven client requests the checksum sidecar for the artifact
    Then the Registry generates a sidecar from Digest "sha256:aaaa...bbbb"
    And the sidecar never trusts a client-supplied checksum

  @functional-requirement @implemented-and-validated @REQ-MVN-001
  Scenario: Generate artifact-level metadata deterministically
    Given Repository "team-releases" stores release artifact "demo-app-1.0.0.jar"
    When the Registry generates A-level metadata for the artifact
    Then the Registry produces artifact-level metadata deterministically
    And the metadata is served alongside the artifact at its Native Path

  @functional-requirement @implemented-and-validated @REQ-MVN-001
  Scenario: Reject a deploy to an unconfigured repository
    Given a Maven client publishes artifact "demo-app-1.0.0.jar" to Repository "unconfigured-repo" with Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.jar"
    When the Registry attempts to store the artifact
    Then the Registry rejects the publish because Repository "unconfigured-repo" is not mounted
    And the Registry does not store any Blob

  @functional-requirement @implemented-and-validated @REQ-MVN-001
  Scenario: Concurrent publish enforces single-writer conditional update
    Given a hosted Repository "team-releases" is mounted
    And two Maven clients concurrently publish identical artifact "demo-app-1.0.0.jar" with Native Path "org/example/demo-app/1.0.0/demo-app-1.0.0.jar"
    When the Registry stores the artifact
    Then the Registry publishes one immutable Blob and one reference for the Native Path
    And an identical duplicate publish is idempotent (succeeds without changing the stored Blob or reference)
    And a different-content publish at the same Native Path is rejected as stale (409)
