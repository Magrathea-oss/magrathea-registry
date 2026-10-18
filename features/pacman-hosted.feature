@magrathea-registry @pacman-hosted
Feature: Hosted Pacman repository publication and distribution

  Business Need:
  As a package publisher and Pacman client
  I want the Registry to derive and publish a complete hosted Pacman release from a submitted package
  So that clients refresh and install from one server-managed repository generation

  Rules:
  - A hosted Repository serves a published file at the distribution mirror layout {repository}/os/{arch}/{file}.
  - A package whose inspected architecture is `any` keeps its canonical identity under `os/any` and is also reachable under each configured client architecture directory used by generated repository metadata.
  - A published file is served unchanged: the read path returns exactly the published bytes.
  - A byte range of a published file is served with 206 partial content and the exact requested bytes, so a client can resume a partially transferred file.
  - A hosted artifact is published from a streamed request body, so content larger than the in-memory request body limit is accepted without materializing it.
  - A publication that exceeds the declared upload capacity is rejected with 413 and publishes nothing.
  - The final Pacman publication workflow accepts only package content from the publisher; generated databases, file listings and signature paths are Registry-owned.
  - Package name, version, architecture and canonical Native Path are derived from the submitted package metadata, never from an HTTP filename.
  - The Registry computes the package Digest from the staged package bytes before invoking the signing authority.
  - Corrupt, truncated, oversized-`.PKGINFO` and unsafe-identity Pacman content is rejected with 422 and its Registry-computed Digest is reported without publishing any output.
  - A validated package submission is retained as an immutable release candidate even when later signing fails.
  - A second package with the same canonical identity and different content is rejected with 409 and does not overwrite the retained candidate.
  - Server signing of the package and generated metadata is the default Repository policy; an unsigned Repository requires an explicit configuration opt-out.
  - A configured signer failure never falls back to an unsigned publication.
  - A generated release set is immutable and becomes current through one conditional atomic pointer switch only after its content has been validated.
  - A file that is not published returns 404.
  - A Repository that is not mounted returns 404 instead of a server error.

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve a published repository database, its signature and its file listing
    Given Repository "pacman-releases" publishes the repository database "pacman-releases.db" for architecture "x86_64"
    And Repository "pacman-releases" publishes the detached signature "pacman-releases.db.sig" for architecture "x86_64"
    And Repository "pacman-releases" publishes the file listing "pacman-releases.files" for architecture "x86_64"
    When a Pacman client refreshes the repository database for architecture "x86_64"
    Then the Registry serves the published database bytes unchanged
    And the Registry serves the published detached signature bytes unchanged
    And the Registry serves the published file listing bytes unchanged
    And a request for a database that is not published returns 404
    And a Repository that is not mounted returns 404 instead of a server error

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve a published package and its detached signature
    Given Repository "pacman-releases" publishes the package "magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst" for architecture "x86_64"
    And Repository "pacman-releases" publishes the package signature "magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst.sig" for architecture "x86_64"
    When a Pacman client downloads the package for architecture "x86_64"
    Then the Registry serves the published package bytes unchanged
    And the Registry serves the published package signature bytes unchanged
    And a request for a package that is not published returns 404

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve an architecture-any package from the client architecture directory
    Given Repository "pacman-releases" publishes the package "magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst" for architecture "any"
    And Repository "pacman-releases" publishes the package signature "magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst.sig" for architecture "any"
    When a Pacman client downloads the package for architecture "x86_64"
    Then the Registry serves the published package bytes unchanged
    And the Registry serves the published package signature bytes unchanged

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve a byte range of a published repository database
    Given Repository "pacman-releases" publishes the repository database "pacman-releases.db" for architecture "x86_64"
    When a Pacman client resumes the repository database download for architecture "x86_64" from byte 10
    Then the Registry serves the byte range from byte 10 with 206 partial content
    And the Registry reports the range as bytes 10-33 of the published database
    And the Registry serves the requested byte range bytes unchanged
    And a byte range request from byte 10 to byte 19 serves 10 bytes with 206 partial content
    And a byte range request for the last 5 bytes serves bytes 29-33 with 206 partial content
    And a byte range that is not satisfiable returns 416 with the total published length
    And a byte range that is malformed is ignored and the published bytes are served with 200

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Publish a package beyond the in-memory body limit within a declared capacity limit
    Given Repository "pacman-releases" accepts a streamed publication for architecture "x86_64"
    When a publisher publishes a 2 MiB package "magrathea-pacman-large-1.0.0-1-x86_64.pkg.tar.zst" for architecture "x86_64" through the hosted artifact route
    Then the Registry publishes the streamed package with the Registry-computed digest
    And the Registry serves the published package bytes unchanged
    And a publisher attempts a 9 MiB package "magrathea-pacman-oversized-1.0.0-1-x86_64.pkg.tar.zst" for architecture "x86_64" through the hosted artifact route
    And the Registry rejects the oversized publication with 413 and a typed capacity error
    And no publication exists at the oversized package address
    And the Registry still serves the published package bytes unchanged

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Derive canonical package identity from submitted content
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response identifies package "magrathea-pacman-fixture" version "1.0.0-1" for architecture "x86_64"
    And the rejected response reports canonical Native Path "os/x86_64/magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst"
    And the rejected response reports the package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And neither the publisher-selected nor canonical package path is visible
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Derive canonical Native Path for an architecture any package
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "any" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response identifies package "magrathea-pacman-fixture" version "1.0.0-1" for architecture "any"
    And the rejected response reports canonical Native Path "os/any/magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst"
    And the rejected response reports the package digest "sha256:d12c75dc4a90f646926961e09d2d50f9fcc6cdc4cade60cb53202dd507fcaa64"
    And neither the publisher-selected nor canonical package path is visible
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Reject malformed package content before signing or publication
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the malformed Pacman fixture with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the malformed package with 422 and a typed package-invalid error
    And the rejected response reports the package digest "sha256:f0d585c2382ee2ce9cd76e2fa250c9d4d730877c298900b01eaf69a575de1f75"
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Reject malformed Pacman package shapes before signing or publication
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits corrupt Zstd Pacman content with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the malformed package with 422 and a typed package-invalid error
    And the rejected response reports the submitted package digest
    And the rejected package-only publication leaves no staged content
    When a publisher submits truncated Pacman content with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the malformed package with 422 and a typed package-invalid error
    And the rejected response reports the submitted package digest
    And the rejected package-only publication leaves no staged content
    When a publisher submits oversized .PKGINFO Pacman content with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the malformed package with 422 and a typed package-invalid error
    And the rejected response reports the submitted package digest
    And the rejected package-only publication leaves no staged content
    When a publisher submits unsafe .PKGINFO identity content with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the malformed package with 422 and a typed package-invalid error
    And the rejected response reports the submitted package digest
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Retain an immutable package release candidate after signing failure
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And neither the publisher-selected nor canonical package path is visible
    When the Registry restarts
    And a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And neither the publisher-selected nor canonical package path is visible
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Reject a second package content under one canonical identity
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    When a publisher submits the conflicting Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the conflicting package with 409 and a typed package-conflict error
    And the rejected response reports the existing release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the rejected response reports the conflicting package digest "sha256:12685cccd103dc21f850e84f80fb8b4313c70062172afe8abad4b72ebac8a9e0"
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And no release candidate document is persisted under package digest "sha256:12685cccd103dc21f850e84f80fb8b4313c70062172afe8abad4b72ebac8a9e0"
    And neither the publisher-selected nor canonical package path is visible
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Migrate a legacy unscoped package identity index before retry
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the retained candidate identity index is rewritten in the legacy unscoped format
    When the Registry restarts
    And a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the legacy Pacman identity index is migrated for Repository "pacman-releases"
    And the rejected package-only publication leaves no staged content

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Require an explicit Repository mapping for legacy candidate indexes
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the retained candidate identity index is rewritten in the legacy unscoped format
    When the Registry restarts without the legacy Repository migration mapping
    Then the Registry refuses startup and preserves the unscoped candidate index
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Package identity conflicts are scoped to a repository
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    Given Repository "pacman-secondary" uses its default server signing policy
    When a publisher submits the conflicting Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:12685cccd103dc21f850e84f80fb8b4313c70062172afe8abad4b72ebac8a9e0"
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits the conflicting Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the conflicting package with 409 and a typed package-conflict error
    And the rejected response reports the existing release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Concurrent package submissions preserve one candidate per canonical identity
    Given Repository "pacman-releases" uses its default server signing policy
    When two publishers concurrently submit different package bytes for one Pacman identity
    Then one submission reaches the signing-unavailable boundary and one is rejected as an identity conflict
    And both concurrent responses identify the same retained release candidate
    And the concurrently rejected package bytes are not retained as a Blob
    And exactly one release candidate document is retained
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @security @partial @REQ-PAC-001
  Scenario: Refuse a GPG keyring inside the Registry data directory
    Given Repository "pacman-releases" uses its default server signing policy
    When the configured GPG keyring points inside registry.data-dir
    Then the Registry refuses to start before accessing a key inside its data directory

  @non-functional-requirement @security @partial @REQ-PAC-001
  Scenario: Fail closed when the configured GPG key is unavailable
    Given Repository "pacman-releases" is configured with a missing GPG signing key
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the rejected response reports release candidate "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the signing failure response does not expose GPG key identifiers
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @security @partial @REQ-PAC-001
  Scenario: Use the configured GPG authority before refusing incomplete publication
    Given Repository "pacman-releases" uses an ephemeral GPG signing authority
    When the signing authority signs the x86_64 package fixture as independent chunks
    Then the detached package signature verifies with the exported public key
    And the authority rotates and signs the same fixture with a new key generation
    Then the rotated detached signature verifies with the exported public key
    And the package signing key generation changes
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 501 and a typed incomplete-publication error
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @security @partial @REQ-PAC-001
  Scenario: Reject package-only publication when no server signing authority is configured
    Given Repository "pacman-releases" uses its default server signing policy
    And Repository "pacman-releases" publishes the repository database "pacman-releases.db" for architecture "x86_64"
    When a publisher submits only package "magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst" through the server-managed publication route
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the previously published repository database remains unchanged
    And no unsigned package or detached signature from the rejected submission is visible
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Qualify a 1200 MiB package on the streamed hosted route
    Given Repository "pacman-releases" accepts a 1200 MiB qualification package for architecture "x86_64" under a 64 MiB maximum heap
    When a publisher streams the qualification package "magrathea-rocm-scale-1200mib.pkg.tar.zst" through the hosted artifact route
    Then the Registry publishes the qualification package with its Registry-computed digest
    And the Registry serves the 1200 MiB qualification package bytes unchanged
    And the Registry serves the qualification package from byte 1073741824 to the end with 206 and unchanged bytes
    When the Registry restarts over the qualification data directory
    Then the Registry still serves the qualification package range from byte 1073741824 unchanged
    And the qualification leaves no staged upload files

  @functional-requirement @not-implemented @REQ-PAC-001
  Scenario: Publish a package as a complete server-managed signed release by default
    Given Repository "pacman-releases" omits a signing-policy override and has a current release
    When a publisher submits only package "magrathea-server-managed-1.0.0-1-x86_64.pkg.tar.zst"
    Then the Registry creates the package detached signature with the Repository package-signing authority
    And the Registry generates and signs the database and file listing for a new immutable release set
    And the Registry atomically makes the complete generated release current
    And the previously current release remains visible until that switch succeeds

  @functional-requirement @not-implemented @REQ-PAC-001
  Scenario: Publish an unsigned server-managed release only when explicitly configured
    Given Repository "pacman-unsigned" explicitly disables server signing and has a current release
    When a publisher submits only package "magrathea-unsigned-1.0.0-1-x86_64.pkg.tar.zst"
    Then the Registry generates the database and file listing for a new immutable release set
    And the generated release contains no package, database or file-listing signature
    And the Registry atomically makes the complete unsigned release current

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Do not claim unsigned publication before complete release generation exists
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects the package-only publication with 501 and a typed incomplete-publication error
    And the rejected package-only publication leaves no staged content
    And no release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And neither the publisher-selected nor canonical package path is visible

  @non-functional-requirement @security @not-implemented @REQ-PAC-001
  Scenario: Keep the current release when the default signing authority is unavailable
    Given Repository "pacman-releases" uses default server signing and has a current release
    And its package-signing authority is unavailable
    When a publisher submits only package "magrathea-signing-failure-1.0.0-1-x86_64.pkg.tar.zst"
    Then the Registry rejects the publication with a typed signing-unavailable error
    And the previously current release remains current
    And no unsigned package or generated metadata from the rejected publication is visible
