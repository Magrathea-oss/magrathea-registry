@magrathea-registry @pacman-hosted
Feature: Hosted Pacman repository distribution serving

  Business Need:
  As a Pacman client
  I want the Registry to serve a hosted Repository at the distribution mirror layout
  So that pacman -Sy refreshes the repository database from the Registry without any Registry-side transformation

  Rules:
  - A hosted Repository serves a published file at the distribution mirror layout {repository}/os/{arch}/{file}.
  - A published file is served unchanged: the read path returns exactly the published bytes.
  - A byte range of a published file is served with 206 partial content and the exact requested bytes, so a client can resume a partially transferred file.
  - A hosted artifact is published from a streamed request body, so content larger than the in-memory request body limit is accepted without materializing it.
  - A publication that exceeds the declared upload capacity is rejected with 413 and publishes nothing.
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
