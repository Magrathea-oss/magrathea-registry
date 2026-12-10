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
    Given Repository "pacman-transitional" publishes the repository database "pacman-transitional.db" for architecture "x86_64"
    And Repository "pacman-transitional" publishes the detached signature "pacman-transitional.db.sig" for architecture "x86_64"
    And Repository "pacman-transitional" publishes the file listing "pacman-transitional.files" for architecture "x86_64"
    When a Pacman client refreshes the repository database for architecture "x86_64"
    Then the Registry serves the published database bytes unchanged
    And the Registry serves the published detached signature bytes unchanged
    And the Registry serves the published file listing bytes unchanged
    And a request for a database that is not published returns 404
    And a Repository that is not mounted returns 404 instead of a server error

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Generate native database and file-list metadata for architecture-any packages
    When the Registry generates Pacman metadata for an architecture-any package in Repository "pacman-releases"
    Then the generated metadata for client architecture "x86_64" contains the architecture-any package and its file listing
    And the generated metadata for client architecture "aarch64" contains the architecture-any package and its file listing

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve a published package and its detached signature
    Given Repository "pacman-transitional" publishes the package "magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst" for architecture "x86_64"
    And Repository "pacman-transitional" publishes the package signature "magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst.sig" for architecture "x86_64"
    When a Pacman client downloads the package for architecture "x86_64"
    Then the Registry serves the published package bytes unchanged
    And the Registry serves the published package signature bytes unchanged
    And a request for a package that is not published returns 404

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve an architecture-any package from the client architecture directory
    Given Repository "pacman-transitional" publishes the package "magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst" for architecture "any"
    And Repository "pacman-transitional" publishes the package signature "magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst.sig" for architecture "any"
    When a Pacman client downloads the package for architecture "x86_64"
    Then the Registry serves the published package bytes unchanged
    And the Registry serves the published package signature bytes unchanged

  @functional-requirement @partial @REQ-PAC-001
  Scenario: Serve a byte range of a published repository database
    Given Repository "pacman-transitional" publishes the repository database "pacman-transitional.db" for architecture "x86_64"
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
    Given Repository "pacman-transitional" accepts a streamed publication for architecture "x86_64"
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
    And a valid scoped replacement index exists beside the legacy index
    When the Registry restarts
    Then the legacy Pacman identity index is migrated for Repository "pacman-releases"
    And the retained candidate identity index is rewritten in the legacy unscoped format
    And a corrupt scoped Pacman identity index is created beside the legacy index
    When the Registry restarts with the corrupt scoped identity index
    Then the Registry refuses migration and preserves both indexes and the candidate
    When the corrupt scoped identity index is removed and the Registry restarts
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

  @non-functional-requirement @security @implemented-and-validated @REQ-PAC-001
  Scenario: Publish a complete release with the default server signing policy
    Given Repository "pacman-releases" uses an ephemeral GPG signing authority
    When the signing authority signs the x86_64 package fixture as independent chunks
    Then the detached package signature verifies with the exported public key
    And the authority rotates and signs the same fixture with a new key generation
    Then the rotated detached signature verifies with the exported public key
    And the package signing key generation changes
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete signed release and serves all generated assets
    And a stale current-release revision cannot replace the visible release
    And an identical package retry leaves the current release revision unchanged
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @security @partial @REQ-PAC-001
  Scenario: Reject package-only publication when no server signing authority is configured
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher submits only package "magrathea-pacman-fixture-1.0.0-1-x86_64.pkg.tar.zst" through the server-managed publication route
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And no previously published repository database exists
    And no unsigned package or detached signature from the rejected submission is visible
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @security @implemented-and-validated @REQ-PAC-001
  Scenario: Require an explicit operation when the configured server key has rotated
    Given Repository "pacman-releases" uses an ephemeral GPG signing authority
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete signed release and serves all generated assets
    And the authority rotates and signs the same fixture with a new key generation
    When the Registry restarts with the rotated signing authority
    And a publisher submits a new package named "magrathea-next" through the server-managed publication route
    Then the Registry rejects the publication because signing-generation change needs an explicit operation
    And the current signed release remains unchanged and the rejected package is not visible
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Qualify a 1200 MiB package on the streamed hosted route
    Given Repository "pacman-transitional" accepts a 1200 MiB qualification package for architecture "x86_64" under a 64 MiB maximum heap
    When a publisher streams the qualification package "magrathea-rocm-scale-1200mib.pkg.tar.zst" through the hosted artifact route
    Then the Registry publishes the qualification package with its Registry-computed digest
    And the Registry serves the 1200 MiB qualification package bytes unchanged
    And the Registry serves the qualification package from byte 1073741824 to the end with 206 and unchanged bytes
    When the Registry restarts over the qualification data directory
    Then the Registry still serves the qualification package range from byte 1073741824 unchanged
    And the qualification leaves no staged upload files

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Qualify a 1200 MiB package-only generated release under bounded memory
    Given Pacman Repository "pacman-unsigned" accepts a 1200 MiB package-only qualification payload under a 64 MiB maximum heap
    When a publisher streams the generated Pacman qualification package to the package-only route
    Then the Registry publishes the generated Pacman release with its computed digest and inspected identity
    And the Registry serves the generated Pacman package bytes unchanged
    And the generated database and file listing index the large Pacman payload
    And the Registry serves the generated Pacman package range from byte 1073741824 to the end unchanged
    When the Registry restarts over the generated Pacman release qualification data
    Then after restart the Registry serves the generated Pacman package range from byte 1073741824 unchanged
    And the generated-release qualification leaves no transient package staging files

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Qualify a signed package-only generated release under bounded memory
    Given Pacman Repository "pacman-releases" accepts a 128 MiB signed package-only qualification payload under a 64 MiB maximum heap
    When a publisher streams the generated Pacman qualification package to the package-only route
    Then the Registry publishes the generated Pacman release with its computed digest and inspected identity
    And the Registry serves the generated Pacman package bytes unchanged
    And the generated database and file listing index the large Pacman payload
    And the signed Pacman package and generated repository metadata signatures verify
    And the Registry serves the generated Pacman package range from byte 104857600 to the end unchanged
    When the Registry restarts over the generated Pacman release qualification data
    Then after restart the Registry serves the generated Pacman package range from byte 104857600 unchanged
    And the signed Pacman package and generated repository metadata signatures verify
    And the generated-release qualification leaves no transient package staging files

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Qualify a signed 1200 MiB package-only generated release under bounded memory
    Given Pacman Repository "pacman-releases" accepts a 1200 MiB signed package-only qualification payload under a 64 MiB maximum heap
    When a publisher streams the generated Pacman qualification package to the package-only route
    Then the Registry publishes the generated Pacman release with its computed digest and inspected identity
    And the Registry serves the generated Pacman package bytes unchanged
    And the generated database and file listing index the large Pacman payload
    And the signed Pacman package and generated repository metadata signatures verify
    And the Registry serves the generated Pacman package range from byte 1073741824 to the end unchanged
    When the Registry restarts over the generated Pacman release qualification data
    Then after restart the Registry serves the generated Pacman package range from byte 1073741824 unchanged
    And the signed Pacman package and generated repository metadata signatures verify
    And the generated-release qualification leaves no transient package staging files

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Qualify a signed 1536 MiB package-only generated release under bounded memory
    Given Pacman Repository "pacman-releases" accepts a 1536 MiB signed package-only qualification payload under a 64 MiB maximum heap
    When a publisher streams the generated Pacman qualification package to the package-only route
    Then the Registry publishes the generated Pacman release with its computed digest and inspected identity
    And the Registry serves the generated Pacman package bytes unchanged
    And the generated database and file listing index the large Pacman payload
    And the signed Pacman package and generated repository metadata signatures verify
    And the Registry serves the generated Pacman package range from byte 1073741824 to the end unchanged
    When the Registry restarts over the generated Pacman release qualification data
    Then after restart the Registry serves the generated Pacman package range from byte 1073741824 unchanged
    And the signed Pacman package and generated repository metadata signatures verify
    And the generated-release qualification leaves no transient package staging files

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Reject an over-capacity package before generated-release staging
    Given Pacman Repository "pacman-unsigned" rejects a 1200 MiB package-only qualification payload above an 1024 MiB capacity under a 64 MiB maximum heap
    When a publisher attempts to stream the over-capacity Pacman qualification package
    Then the generated-release route rejects the package with typed 413 before retaining or publishing it
    And the generated-release qualification leaves no transient package staging files

  @non-functional-requirement @operational @large-qualification @partial @REQ-PAC-001
  Scenario: Reject an over-capacity package without Content-Length
    Given Pacman Repository "pacman-unsigned" rejects a 16 MiB package-only qualification payload above an 8 MiB capacity under a 64 MiB maximum heap
    When a publisher streams the over-capacity Pacman qualification package without Content-Length
    Then the generated-release route rejects the package with typed 413 before retaining or publishing it
    And the generated-release qualification leaves no transient package staging files

  @non-functional-requirement @security @partial @REQ-PAC-001
  Scenario: Reject package requests whose Content-Length does not match the body
    Given Pacman Repository "pacman-unsigned" enforces an 8 MiB upload capacity
    When a publisher sends an over-capacity package body with Content-Length 1 and then truncates a body whose declared Content-Length exceeds the capacity
    Then neither mismatched Content-Length request retains a candidate or changes the current release

  @functional-requirement @implemented-and-validated @REQ-PAC-001
  Scenario: Publish a complete unsigned release only when explicitly configured
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    And the unsigned release exposes no detached signature assets
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @resilience @implemented-and-validated @REQ-PAC-001
  Scenario: Do not expose a candidate when native metadata generation is unavailable
    Given Repository "pacman-unsigned" explicitly disables signing and has no repo-add executable
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry rejects Pacman metadata generation with a typed 503 error
    And the release candidate document is persisted under package digest "sha256:fc51ae30174cf2c41fd63a53fe3360293d6263c5e55ed0b1f7e7b1589fc8b857"
    And no previously published repository database exists
    And no unsigned package or detached signature from the rejected submission is visible
    And the rejected package-only publication leaves no staged content

  @functional-requirement @implemented-and-validated @REQ-PAC-001
  Scenario: Index an architecture-any package for every configured client architecture
    Given Repository "pacman-unsigned" explicitly disables server signing and supports architectures "x86_64,aarch64"
    When a publisher submits the real Pacman fixture for architecture "any" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    And the any package is available under client architecture "aarch64" and its generated index
    And the unsigned release exposes no detached signature assets

  @functional-requirement @implemented-and-validated @REQ-PAC-001
  Scenario: Resume a generated current-release database after Registry restart
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    When the current unsigned release database is downloaded with a byte range after restart
    Then the Registry serves the byte range from byte 10 with 206 partial content
    And the Registry reports the current-release range against the published database length
    And the Registry serves the requested byte range bytes unchanged
    And the current release package remains available after restart

  @functional-requirement @implemented-and-validated @REQ-PAC-001
  Scenario: Reject direct Native Path writes to a package-only Pacman Repository
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher attempts a direct Native Path write to "pacman-releases.db"
    Then the Registry rejects direct Pacman publication with 403 and a typed Registry-owned-path error
    And the current-release pointer remains inaccessible to hosted artifact reads

  @non-functional-requirement @security @implemented-and-validated @REQ-PAC-001
  Scenario: Preserve the current release when a later signing attempt fails after restart
    Given Repository "pacman-releases" uses an ephemeral GPG signing authority
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete signed release and serves all generated assets
    When the Registry restarts without its configured GPG signing authority
    And a publisher submits a new package named "magrathea-next" through the server-managed publication route
    Then the Registry rejects the package-only publication with 503 and a typed signing-unavailable error
    And the current signed release remains unchanged and the rejected package is not visible
    And the rejected package-only publication leaves no staged content

  @non-functional-requirement @consistency @partial @REQ-PAC-001
  Scenario: Concurrent server-managed publications keep the current release complete
    Given Repository "pacman-releases" uses an ephemeral GPG signing authority
    When two publishers concurrently submit packages with different Pacman identities
    Then the concurrent publication result is one complete release with every accepted package and both retained candidates

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Retain the previous immutable release and assets after publication
    Given Repository "pacman-releases" uses an ephemeral GPG signing authority
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete signed release and serves all generated assets
    When a publisher submits a new package named "magrathea-next" through the server-managed publication route
    Then the Registry publishes a new complete release and retains the previous generation and its assets for rollback

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Fail closed when the current immutable release document is corrupt
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    When the current immutable release document is corrupted and the Registry restarts
    Then distribution reads fail closed with typed 503 and the candidate remains retained

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Cancel an incomplete package-only upload and clean its staging
    Given Repository "pacman-releases" uses its default server signing policy
    When a publisher cancels a package-only request after the Registry has staged request bytes
    Then cancellation removes the staged upload without retaining a candidate or changing the current release

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Cancel publication during native metadata generation and recover its workspace
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    When the Registry restarts with a pausing repo-add executable
    And a publisher cancels a new package publication after native metadata generation starts
    Then cancellation terminates repo-add, removes the metadata workspace, retains the candidate, and preserves the current release

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Cancel publication while generated metadata is being stored as an immutable Blob
    Given Repository "pacman-unsigned" has a current release and a controlled large metadata generator
    When a publisher cancels publication while a generated metadata Blob is being staged
    Then cancellation removes partial metadata storage and workspace, retains the candidate, and preserves the current release

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Cancel package-only publication while GPG signing is active
    Given Repository "pacman-releases" uses an ephemeral GPG authority with a controllable signing process
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete signed release and serves all generated assets
    When a publisher cancels package publication while the GPG signer is active
    Then cancellation terminates the GPG signer, retains the candidate, and preserves the current release

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Cancel package-only publication while generated metadata is being signed
    Given Repository "pacman-releases" uses an ephemeral GPG authority with a controllable signing process
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete signed release and serves all generated assets
    When a publisher cancels package publication while generated metadata signing is active
    Then cancellation terminates the GPG signer, retains the candidate, and preserves the current release

  @non-functional-requirement @consistency @partial @REQ-PAC-001
  Scenario: Cancel publication while the atomic current-pointer switch is staged
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    When a publisher cancels a new release while the current-pointer switch is waiting for its commit claim
    Then cancellation removes the uncommitted pointer staging, retains the candidate, and preserves the current release

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Recover an uncommitted current-pointer reference session after Registry restart
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    When the Registry restarts with an uncommitted current-pointer reference session
    Then startup recovery removes the uncommitted pointer session and stale claim while preserving the current release

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Startup recovery does not remove another live Registry instance's staging
    Given Repository "pacman-unsigned" explicitly disables server signing
    When another Registry instance starts while staged Blob, reference and Upload Session files exist
    Then its startup recovery preserves all staging owned by the active instance

  @non-functional-requirement @resilience @partial @REQ-PAC-001
  Scenario: Recover a partial immutable Blob write after Registry restart
    Given Repository "pacman-unsigned" explicitly disables server signing
    When a publisher submits the real Pacman fixture for architecture "x86_64" with HTTP filename "publisher-choice.pkg.tar.zst"
    Then the Registry publishes a complete unsigned release and serves generated assets
    When a partial streamed Blob temporary file remains before Registry restart
    Then startup recovery removes the partial Blob temporary file and preserves the current release
