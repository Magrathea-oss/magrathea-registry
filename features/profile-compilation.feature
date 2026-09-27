@magrathea-registry @profile-compilation
Feature: Compile profiles into repositories without mounting abstract behavior

  Business Need:
  As a Registry operator
  I want profile compilation to separate behavior bundles from repository instances
  So that Abstract Profiles are validated but never mounted and Concrete Profiles become actual Repositories

  Rules:
  - A Profile is compiled by the Registry; an Abstract Profile is a validated behavior bundle and a Concrete Profile is a repository instance.
  - An Abstract Profile is validated but never mounted as a Repository.
  - A Concrete Profile instantiates a Repository by selecting bundled behavior and declaring a Native Path.
  - In the MVP, a Concrete Profile cannot add or replace protocol rules; it can only select and parameterize bundled behavior.
  - A Concrete Repository uses server signing when its signing policy is omitted and disables signing only through an explicit policy.
  - Profile inheritance must be acyclic; a cycle is rejected at compilation.

  @functional-requirement @implemented-and-validated @REQ-PRO-001
  Scenario: Validate an Abstract Profile without mounting it
    Given an Abstract Profile "maven-hosted" is registered in the Registry
    And "maven-hosted" declares hosted behavior without a Native Path
    When the Registry compiles the Abstract Profile "maven-hosted"
    Then the Registry validates "maven-hosted" against the protocol schema
    And the Registry records "maven-hosted" as validated and abstract
    And the Registry never mounts "maven-hosted" as a Repository

  @functional-requirement @implemented-and-validated @REQ-PRO-001
  Scenario: Instantiate a Concrete Profile as a Repository
    Given a Concrete Profile "team-releases" inherits the Abstract Profile "maven-hosted"
    And "team-releases" selects the hosted behavior and declares Native Path "team-releases"
    When the Registry compiles the Concrete Profile "team-releases"
    Then the Registry instantiates a Repository of Kind hosted at Native Path "team-releases"
    And the Repository "team-releases" is mountable in the Registry

  @functional-requirement @implemented-and-validated @REQ-PRO-001
  Scenario: Reject an inheritance cycle at compilation
    Given the Abstract Profile "docker-group" inherits the Concrete Profile "edge-group"
    And the Concrete Profile "edge-group" inherits the Abstract Profile "docker-hosted"
    And the Abstract Profile "docker-hosted" inherits the Abstract Profile "docker-group"
    When the Registry compiles the cyclic profile set
    Then the Registry rejects compilation with an inheritance cycle error
    And no Repository is instantiated from any profile in the cycle

  @functional-requirement @implemented-and-validated @REQ-PRO-001
  Scenario: Reject an unknown profile identifier with a typed invalid-request outcome
    Given the Registry is asked to compile the profile id "no-such-profile"
    When the Registry compiles the requested profile set
    Then the Registry rejects the request with an invalid-request error naming "no-such-profile" as the unknown profile id
    And no Repository is instantiated and no Abstract Profile is validated from the unknown identifier

  @functional-requirement @config-only @REQ-PRO-001
  Scenario Outline: Compile the Repository signing policy
    Given a Concrete hosted Profile "pacman-policy" has signing policy "<declaration>"
    When the Registry compiles the requested profile set
    Then the compiled Repository uses signing mode "<effective-mode>"

    Examples:
      | declaration | effective-mode |
      | omitted     | server         |
      | disabled    | disabled       |
