@magrathea-registry @repository-mounting
Feature: Mount repositories under globally unique names with kind-specific constraints

  Business Need:
  As a Registry operator
  I want mounting to enforce kind-specific wiring and global name uniqueness
  So that hosted Repositories have no Upstream, proxy Repositories require an Upstream and a Cache, group Repositories require acyclic compatible Members, and no Repository name is mounted twice

  Rules:
  - A Mount attaches a compiled Concrete Profile to the Registry under a globally unique Repository name.
  - A hosted Repository has no Upstream.
  - A proxy Repository requires a declared Upstream and a Cache.
  - A group Repository requires Members that are compatible and acyclic; Member Order and First Valid Member govern group routing and a group may be Read-only.
  - A Repository name is globally unique in the Registry; a duplicate Mount is rejected.

  @functional-requirement @implemented-and-validated @REQ-PRO-002
  Scenario: Mount a hosted Repository without an Upstream
    Given a compiled Concrete Profile "team-releases" of Kind hosted
    When an operator mounts Repository "team-releases" in the Registry
    Then the Registry mounts Repository "team-releases" with Kind hosted
    And Repository "team-releases" requires no Upstream

  @functional-requirement @implemented-and-validated @REQ-PRO-002
  Scenario: Mount a proxy Repository with a declared Upstream and a Cache
    Given a compiled Concrete Profile "central-mirror" of Kind proxy
    And "central-mirror" declares Upstream "https://repo.maven.example.test"
    And "central-mirror" declares a Cache
    When an operator mounts Repository "central-mirror" in the Registry
    Then the Registry mounts Repository "central-mirror" with Kind proxy
    And the mounted Repository "central-mirror" uses the declared Upstream and Cache

  @functional-requirement @implemented-and-validated @REQ-PRO-002
  Scenario: Reject mounting a proxy Repository without an Upstream or a Cache
    Given a compiled Concrete Profile "central-mirror" of Kind proxy
    And "central-mirror" declares no Upstream and no Cache
    When an operator attempts to mount Repository "central-mirror" in the Registry
    Then the Registry rejects the Mount with a missing Upstream and Cache error
    And the Registry does not mount Repository "central-mirror"

  @functional-requirement @not-implemented @REQ-PRO-002
  Scenario: Mount a group Repository with acyclic compatible Members
    Given a compiled Concrete Profile "combined-release-snapshot" of Kind group
    And "combined-release-snapshot" declares Members "team-releases" and "central-mirror" in Member Order
    When an operator mounts Repository "combined-release-snapshot" in the Registry
    Then the Registry validates that the Members are compatible and acyclic
    And the Registry mounts Repository "combined-release-snapshot" with Kind group
    And group routing uses Member Order and First Valid Member

  @functional-requirement @not-implemented @REQ-PRO-002
  Scenario: Reject mounting a group Repository with cyclic or incompatible Members
    Given a compiled Concrete Profile "cycle-group" of Kind group
    And "cycle-group" declares Members "a-group" and "b-group"
    And Member "a-group" transitively includes Member "b-group" while "b-group" includes "a-group"
    When an operator attempts to mount Repository "cycle-group" in the Registry
    Then the Registry rejects the Mount with a cyclic or incompatible Members error
    And the Registry does not mount Repository "cycle-group"

  @functional-requirement @implemented-and-validated @REQ-PRO-002
  Scenario: Reject a duplicate Mount of a globally unique Repository name
    Given the Registry already mounts Repository "team-releases"
    When an operator attempts to Mount another Repository named "team-releases"
    Then the Registry rejects the duplicate Mount
    And the Registry keeps the existing Repository "team-releases"

  @functional-requirement @operational @partial @REQ-PRO-002
  Scenario: Reject Registry startup for duplicate Repository names in bundled Concrete Profiles
    Given the Registry is configured with these bundled Concrete Profile documents:
      | Document                  | Repository name | Kind   | Native Path     |
      | team-releases-first.yaml  | team-releases   | hosted | releases-first  |
      | team-releases-second.yaml | team-releases   | hosted | releases-second |
    When an operator starts the Registry
    Then Registry startup fails with a diagnostic identifying duplicate Repository name "team-releases"
    And no Repositories from the rejected configuration are available
