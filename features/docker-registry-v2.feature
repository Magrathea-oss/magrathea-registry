@magrathea-registry @docker-registry-v2
Feature: Docker Registry V2 protocol for hosted OCI repositories

  Business Need:
  As a Docker client
  I want the Registry to speak the Docker Registry V2 API
  So that a real docker push and docker pull work against hosted OCI repositories

  Rules:
  - The Registry exposes the Docker Registry V2 API under the /v2/ base path for mounted hosted Repositories.
  - A Docker name maps to a hosted Repository: the first segment is the Repository name and the remainder is the image path within the Repository.
  - A Blob is immutable and Digest-addressed; the Registry computes the Digest from the content and never trusts a client-supplied one.
  - A Manifest is stored by image path and referenced by a Tag or Digest ref.
  - A Blob upload uses an Upload Session: POST starts it, PATCH appends chunks, PUT commits it with a Digest.
  - Blob and Manifest reads return the Registry-computed content digest header and 404 when the address is absent.
  - Tags list returns the Tags stored for the image path.

  @functional-requirement @not-implemented @REQ-OCI-001
  Scenario: Ping the Registry V2 API version
    Given a hosted Repository "docker-releases" is mounted in the Registry
    When a Docker client requests GET "/v2/"
    Then the Registry responds 200
    And the Registry returns the header "Docker-Distribution-Api-Version: registry/2.0"

  @functional-requirement @not-implemented @REQ-OCI-001
  Scenario: Upload a blob through the Registry V2 upload session
    Given a hosted Repository "docker-releases" is mounted in the Registry
    And a Docker client pushes image "docker-releases/real-image"
    When the Docker client starts a blob upload with POST "/v2/docker-releases/real-image/blobs/uploads/"
    Then the Registry responds 202 with Location "/v2/docker-releases/real-image/blobs/uploads/<upload-id>"
    And the Registry opens an Upload Session for the blob
    When the Docker client appends a chunk with PATCH "/v2/docker-releases/real-image/blobs/uploads/<upload-id>"
    Then the Registry responds 202 with Range "bytes=0-<offset>"
    And the Upload Session records the appended chunk
    When the Docker client commits the upload with PUT "/v2/docker-releases/real-image/blobs/uploads/<upload-id>" with digest "sha256:aaaa...bbbb"
    Then the Registry computes the Digest from the content
    And the Registry verifies the client-supplied digest matches the computed Digest
    And the Registry responds 201 with header "Docker-Content-Digest: sha256:aaaa...bbbb"
    And the Registry stores the Blob at image path "real-image/blobs/sha256:aaaa...bbbb"

  @functional-requirement @not-implemented @REQ-OCI-001
  Scenario: Download a blob by Digest
    Given a hosted Repository "docker-releases" is mounted in the Registry
    And the Registry stores Blob "sha256:aaaa...bbbb" at image path "real-image/blobs/sha256:aaaa...bbbb"
    When a Docker client requests GET "/v2/docker-releases/real-image/blobs/sha256:aaaa...bbbb"
    Then the Registry responds 200 with the Blob bytes
    And the Registry returns the header "Docker-Content-Digest: sha256:aaaa...bbbb"
    And a HEAD request for the same Blob responds 200
    When a Docker client requests the absent Blob at Digest "sha256:zzzz...cccc"
    Then the Registry responds 404
    And a HEAD request for the absent Blob responds 404

  @functional-requirement @not-implemented @REQ-OCI-001
  Scenario: Upload a manifest by ref
    Given a hosted Repository "docker-releases" is mounted in the Registry
    When a Docker client puts Manifest "real-image" at ref "latest" with PUT "/v2/docker-releases/real-image/manifests/latest"
    Then the Registry stores the Manifest at image path "real-image/manifests/latest"
    And the Registry computes the Digest of the Manifest
    And the Registry responds 201 with header "Docker-Content-Digest: sha256:dddd...eeee"

  @functional-requirement @not-implemented @REQ-OCI-001
  Scenario: Download a manifest by ref
    Given a hosted Repository "docker-releases" is mounted in the Registry
    And the Registry stores Manifest "real-image" at ref "latest"
    When a Docker client requests GET "/v2/docker-releases/real-image/manifests/latest"
    Then the Registry responds 200 with the Manifest
    And the Registry returns the header "Docker-Content-Digest: sha256:dddd...eeee"
    And a HEAD request for the same Manifest responds 200
    When a Docker client requests the absent Manifest at ref "missing"
    Then the Registry responds 404
    And a HEAD request for the absent Manifest responds 404

  @functional-requirement @not-implemented @REQ-OCI-001
  Scenario: List tags for an image path
    Given a hosted Repository "docker-releases" is mounted in the Registry
    And the Registry stores Manifests "real-image" at refs "latest" and "1.0.0"
    When a Docker client requests GET "/v2/docker-releases/real-image/tags/list"
    Then the Registry responds 200
    And the Registry returns the Tags "latest" and "1.0.0" for image path "real-image"
