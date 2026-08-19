@magrathea-registry @cas-blobstore
Feature: Content-addressed immutable blob store

  Business Need:
  As a package publisher
  I want uploads to create immutable Digest-addressed Blobs
  So that identical content is stored once and existing content can never be overwritten

  Rules:
  - A Blob is immutable and addressed by its Registry-computed Digest.
  - The Registry computes the Digest from the content; a client-supplied digest is not trusted.
  - Uploading content whose Digest already exists is deduplicated and returns the existing Blob.
  - An existing Blob cannot be overwritten; a write to an existing Digest address is rejected.

  @functional-requirement @not-implemented @REQ-CAS-001
  Scenario: Upload creates an immutable Digest-addressed Blob
    Given a publisher uploads content "demo-app-1.0.0.jar" to the Registry
    When the Registry stores the content as a Blob
    Then the Registry computes a Digest from the content
    And the Blob is addressed by the computed Digest
    And the Blob is immutable

  @functional-requirement @not-implemented @REQ-CAS-001
  Scenario: Deduplicate identical content
    Given the Registry already stores Blob "sha256:aaaa...bbbb" for content "demo-app-1.0.0.jar"
    When a publisher uploads identical content "demo-app-1.0.0.jar" again
    Then the Registry computes the same Digest "sha256:aaaa...bbbb"
    And the Registry returns the existing Blob without storing new content

  @functional-requirement @not-implemented @REQ-CAS-001
  Scenario: Reject overwriting an existing Blob
    Given the Registry stores immutable Blob "sha256:aaaa...bbbb"
    When a writer attempts to replace the content at Digest "sha256:aaaa...bbbb"
    Then the Registry rejects the write with an immutability error
    And the Blob "sha256:aaaa...bbbb" remains unchanged
