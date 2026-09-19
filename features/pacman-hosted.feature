@magrathea-registry @pacman-hosted
Feature: Hosted Pacman repository distribution serving

  Business Need:
  As a Pacman client
  I want the Registry to serve a hosted Repository at the distribution mirror layout
  So that pacman -Sy refreshes the repository database from the Registry without any Registry-side transformation

  Rules:
  - A hosted Repository serves a published file at the distribution mirror layout {repository}/os/{arch}/{file}.
  - A published file is served unchanged: the read path returns exactly the published bytes.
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
