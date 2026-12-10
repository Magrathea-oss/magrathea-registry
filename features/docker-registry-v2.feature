@magrathea-registry @docker-registry-v2
Feature: Docker Registry V2 protocol for hosted OCI repositories

  Business Need:
  As a Docker client
  I want the Registry to speak the Docker Registry V2 API
  So that a real docker push and docker pull work against hosted OCI repositories

  Rules:
  - The Registry exposes the Docker Registry V2 API under the /v2/ base path for hosted Repositories whose compiled profile declares the `registry-v2` API capability.
  - A Docker name maps to a hosted Repository: the first segment is the Repository name and the remainder is the image path within the Repository.
  - A Blob is immutable and Digest-addressed; the Registry computes the Digest from the content and never trusts a client-supplied one.
  - A Manifest is stored by image path and referenced by a Tag or Digest ref.
  - A Manifest may be published only when every Blob it references (its config and layers) is already published for the same Repository and image path.
  - A Manifest request document is bounded by the declared document bound, because the Registry must hold the whole document to digest and validate it; a document beyond that bound is rejected with a typed error and publishes nothing.
  - A Blob upload uses an Upload Session: POST starts it, PATCH appends chunks, PUT commits it with a Digest.
  - An Upload Session stages accepted content on disk rather than in request memory, its cumulative size is bounded by the declared upload capacity, and a session that exceeds that capacity is rejected with a typed error, discarded and publishes nothing.
  - Staged bytes left by an abandoned Upload Session are reclaimed, and the abandoned session is unavailable to GET, PATCH, PUT and DELETE afterwards.
  - A PATCH chunk body is streamed into the staged content, so an accepted chunk is bounded by the declared upload capacity rather than by the in-memory body limit, and a chunk that crosses that capacity is rejected without publishing anything.
  - A Blob upload may instead be a cross-Repository mount: the Registry reuses the Digest the source Docker name publishes and adds only a Repository-scoped reference for the target image path.
  - Blob and Manifest reads return the Registry-computed content digest header and 404 when the address is absent.
  - A Blob read answers a partial Range request with 206, the exact requested span and the stored total in Content-Range; an unsatisfiable range answers 416 with that total, and a malformed range is ignored in favour of the whole Blob.
  - Tags list returns the Tags stored for the image path.
  - The Registry catalog lists only hosted Repositories with the `registry-v2` API capability, paged with a bounded continuation.
  - A Manifest reference may be removed by Tag or Digest address; the stored content stays addressable through any other reference.
  - A Blob address may be removed for one Repository image scope; the content-addressed bytes stay readable through any other scope that published them.
  - A Manifest document is validated against its descriptors: image descriptors must be published Blobs, index descriptors must be published Manifests, declared sizes must match stored content lengths, and an index child media type must match the persisted child Manifest type.

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Ping the Registry V2 API version
    Given the Registry V2 API has mounted Repository "docker-releases"
    When a client checks both Registry V2 API base paths
    Then both API base paths advertise version "registry/2.0"

  @functional-requirement @partial @REQ-OCI-001
  Scenario Outline: Return a typed unknown-name error when a Docker name is not available
    Given the Registry V2 API has mounted Repository "docker-releases"
    When a client sends "<Method>" to Registry V2 path "<Path>"
    Then the Registry responds 404 with Docker error code "NAME_UNKNOWN"

    Examples:
      | Method | Path                                                                                                    |
      | GET    | missing-releases/image/blobs/sha256:0000000000000000000000000000000000000000000000000000000000000000 |
      | GET    | missing-releases/image/tags/list                                                                        |
      | POST   | missing-releases/image/blobs/uploads                                                                    |
      | DELETE | missing-releases/image/manifests/latest                                                                 |
      | GET    | registry-v2-group/image/blobs/sha256:0000000000000000000000000000000000000000000000000000000000000000 |
      | GET    | team-releases/image/blobs/sha256:0000000000000000000000000000000000000000000000000000000000000000 |
      | GET    | registry-v2-group/image/tags/list                                                                        |
      | POST   | registry-v2-group/image/blobs/uploads                                                                    |
      | DELETE | registry-v2-group/image/manifests/latest                                                                 |

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Upload a blob through the Registry V2 upload session
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When the client commits final chunk "last" with the SHA-256 Digest of "first-last"
    Then the Registry publishes Blob content "first-last" with its computed Digest
    And the upload responses identify the session, accepted byte range and published Blob Location

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Commit a Blob upload beyond the in-memory body limit within a declared capacity
    Given an Upload Session for image "docker-releases/real-image" accepts a streamed final body under a lowered in-memory limit with a declared capacity of 8 MiB
    When the client commits a final chunk of 2 MiB
    Then the Registry publishes the committed 2 MiB Blob and serves it unchanged
    And the Registry rejects a final chunk of 9 MiB against the declared capacity with a typed error
    And the rejected commit publishes nothing, discards its Upload Session and leaves the earlier Blob served

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Reclaim staging left by an abandoned Upload Session
    Given an Upload Session for image "docker-releases/real-image" stages on disk with an idle timeout of 1 millisecond
    When a client abandons that Upload Session after appending a chunk and a second Upload Session is started
    Then the Registry reclaims the staged bytes of the abandoned Upload Session
    And the abandoned Upload Session is unavailable to GET PATCH PUT and DELETE while its content stays unpublished

  @non-functional-requirement @resilience @partial @REQ-OCI-001
  Scenario: A sibling Registry does not reclaim a chunk while its body is in flight
    Given an Upload Session for image "docker-releases/real-image" uses an immediate idle timeout
    When a different Registry starts an Upload Session cleanup while a chunk body is in flight
    Then the in-flight chunk completes and its Upload Session remains resumable

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Append a chunk beyond the in-memory body limit within a declared capacity
    Given an Upload Session for image "docker-releases/real-image" accepts a streamed chunk under a lowered in-memory limit with a declared capacity of 8 MiB
    When a client appends a chunk of 3 MiB at the acknowledged offset
    Then the Registry accepts the streamed chunk and reports the accumulated range
    When the client commits the staged content with its SHA-256 Digest
    Then the Registry publishes the committed 3 MiB Blob and serves it unchanged
    And the Registry rejects a chunk of 9 MiB at the acknowledged offset against the declared capacity with a typed error
    And the rejected chunk publishes nothing and discards its Upload Session

  @non-functional-requirement @operational @large-qualification @partial @REQ-OCI-001
  Scenario: Qualify a 1200 MiB monolithic Registry V2 Blob commit
    Given Registry V2 image "docker-releases/real-image" accepts a 1200 MiB monolithic qualification Blob under a 64 MiB maximum heap
    When a client commits the qualification Blob in one final PUT
    Then the Registry commits the qualification Blob with its client-computed Digest
    And Registry V2 serves the 1200 MiB qualification Blob bytes unchanged
    When the Registry restarts over the qualification data directory
    Then Registry V2 still serves the qualification Blob from byte 1073741824 unchanged
    And the qualification leaves no staged upload files

  @non-functional-requirement @operational @large-qualification @partial @REQ-OCI-001
  Scenario: Qualify a 1200 MiB chunked Registry V2 Blob upload
    Given Registry V2 image "docker-releases/real-image" accepts a 1200 MiB chunked qualification Blob under a 64 MiB maximum heap
    When a client appends the qualification Blob in chunks of 700 MiB and 500 MiB and commits it
    Then the Registry acknowledges both qualification chunks and commits their client-computed Digest
    And Registry V2 serves the 1200 MiB qualification Blob bytes unchanged
    When the Registry restarts over the qualification data directory
    Then Registry V2 still serves the qualification Blob from byte 1073741824 unchanged
    And the qualification leaves no staged upload files

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Reject a Manifest document beyond the declared document bound
    Given a Manifest document bound of 4 MiB for image "docker-releases/real-image"
    When a client publishes a valid padded Manifest document of 8 MiB
    Then the Registry rejects the Manifest document with a typed bound error
    And the rejected Manifest publishes no reference and stores no content
    When a client publishes a valid padded Manifest document of 1 MiB
    Then the Registry publishes the Manifest document and serves it

  @functional-requirement @resilience @partial @REQ-OCI-001
  Scenario: Reject a Manifest document while its body is still arriving
    Given a Manifest document bound of 1 MiB for image "docker-releases/real-image"
    When a client publishes a valid padded Manifest document of 12 MiB
    Then the Registry rejects the Manifest document with a typed bound error
    And the rejection reports the crossing byte count at the declared bound rather than the whole body
    And the rejected Manifest publishes no reference and stores no content
    And cancelling the rejected Manifest request does not double-release a pooled body buffer

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Mount a Blob published by another hosted Repository without uploading it
    Given hosted Repository "docker-releases" stores Blob content "registry-v2-mount" for image "real-image"
    When a Docker client mounts that Blob from its source Repository into Repository "oci-releases" image "real-image"
    Then the Registry responds 201 with the mounted Blob Digest and canonical Location
    And the mounted Blob returns the original bytes while the source Repository keeps its own reference

  @functional-requirement @resilience @partial @REQ-OCI-001
  Scenario Outline: Fall back to an Upload Session when a Blob mount is unavailable
    Given hosted Repository "docker-releases" stores Blob content "registry-v2-mount" for image "real-image"
    When a Docker client mounts <Digest> from <Source> into Repository "oci-releases" image "real-image"
    Then the Registry starts an ordinary Upload Session without publishing the Blob

    Examples:
      | Digest                                                                     | Source                       |
      | "sha256:0000000000000000000000000000000000000000000000000000000000000000" | "docker-releases/real-image" |
      | "not-a-digest"                                                             | "docker-releases/real-image" |
      | "sha256:0000000000000000000000000000000000000000000000000000000000000000" | "absent-releases/real-image" |

  @functional-requirement @security @partial @REQ-OCI-001
  Scenario Outline: Reject using an Upload Session through another Repository or image
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When a client attempts <Method> on that Upload Session through image "<Other image>"
    Then the Registry rejects the request as an unknown Upload Session without publishing a Blob
    And the original image can still commit exactly "first-last"

    Examples:
      | Method | Other image                 |
      | PATCH  | oci-releases/real-image      |
      | PATCH  | docker-releases/other-image  |
      | PUT    | oci-releases/real-image      |
      | PUT    | docker-releases/other-image  |
      | GET    | oci-releases/real-image      |
      | GET    | docker-releases/other-image  |
      | DELETE | oci-releases/real-image      |
      | DELETE | docker-releases/other-image  |

  @functional-requirement @security @partial @REQ-OCI-001
  Scenario Outline: Reject an invalid range outside the Upload Session scope without disclosing its offset
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When a client attempts <Method> with an invalid Content-Range through image "<Other image>"
    Then the Registry rejects the request as an unknown Upload Session without publishing a Blob
    And the rejected upload response discloses no session position or continuation
    And the original image can still commit exactly "first-last"

    Examples:
      | Method | Other image                |
      | PATCH  | oci-releases/real-image     |
      | PATCH  | docker-releases/other-image |
      | PUT    | oci-releases/real-image     |
      | PUT    | docker-releases/other-image |

  @functional-requirement @resilience @partial @REQ-OCI-001
  Scenario: Retry an Upload Session after a mismatched final Digest
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When the client commits final chunk "corrupt" with the SHA-256 Digest of "first-last"
    Then the Registry rejects the mismatched Digest without publishing the Blob
    And the original image can still commit exactly "first-last"

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario Outline: Reject an upload chunk with an inconsistent byte range
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When a client appends chunk "last" with Content-Range "<Range>"
    Then the Registry rejects the range and reports the unchanged accepted offset
    And the rejected upload response identifies the original session and continuation Location
    And the original image can still commit exactly "first-last"

    Examples:
      | Range |
      | 0-3   |
      | 6-10  |

  @functional-requirement @resilience @partial @REQ-OCI-001
  Scenario Outline: Reject a malformed upload byte range without losing accepted chunks
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When a client appends chunk "last" with Content-Range "<Range>"
    Then the Registry rejects the range and reports the unchanged accepted offset
    And the rejected upload response identifies the original session and continuation Location
    And the original image can still commit exactly "first-last"

    Examples:
      | Range                                   |
      | not-a-range                             |
      | bytes 6-9/10                            |
      | 6-9223372036854775808                   |
      | 9223372036854775808-9223372036854775811 |
      |                                         |

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Append an upload chunk at its acknowledged offset
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When a client appends chunk "last" with Content-Range "6-9"
    Then the Registry accepts the range ending at byte 9
    When the client commits final chunk "" with the SHA-256 Digest of "first-last"
    Then the Registry publishes Blob content "first-last" with its computed Digest

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario Outline: Reject a final upload chunk with an invalid byte range
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When the client commits final chunk "last" with Content-Range "<Range>" and the SHA-256 Digest of "first-last"
    Then the Registry rejects the final range without publishing or consuming the Upload Session
    And the original image can still commit exactly "first-last"

    Examples:
      | Range                 |
      | 0-3                   |
      | 6-10                  |
      | bytes 6-9/10          |
      | 6-9223372036854775808 |

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Commit the final upload chunk at its acknowledged offset
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When the client commits final chunk "last" with Content-Range "6-9" and the SHA-256 Digest of "first-last"
    Then the Registry publishes Blob content "first-last" with its computed Digest

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Inspect and cancel an Upload Session
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When the client inspects that Upload Session
    Then the Registry reports the accepted byte range and session identity
    When the client cancels that Upload Session
    Then the Upload Session is unavailable to GET PATCH PUT and DELETE and no Blob was published

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario: Only one concurrent commit consumes an Upload Session
    Given an Upload Session for image "docker-releases/real-image" contains chunk "first-"
    When two clients concurrently commit different final chunks to that Upload Session
    Then exactly one Blob is published and the consumed Upload Session cannot be reused

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Download a blob by Digest
    Given hosted Repository "docker-releases" stores Blob content "registry-v2-download" for image "real-image"
    When a Docker client downloads that Blob by its SHA-256 Digest
    Then the Registry responds 200 with the original Blob bytes and its computed Digest
    And HEAD finds the same Blob with its Digest while GET and HEAD reject an absent Digest

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Resume a Blob download by byte range
    Given hosted Repository "docker-releases" stores Blob content "registry-v2-download" for image "real-image"
    When a Docker client resumes that Blob download from byte 6
    Then the Registry responds 206 with the remaining Blob bytes and the stored total in Content-Range
    And the Registry reports the Blob Digest and the Blob media type for the partial response
    And the Registry answers an unsatisfiable Blob byte range with the stored total
    And the Registry serves the whole Blob when the client resumes without a valid byte range

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Upload a manifest by ref
    Given an OCI Manifest with a stored config Blob for image "docker-releases/real-image"
    When a client publishes that Manifest at ref "latest"
    Then the Registry publishes the exact Manifest by Tag and computed Digest
    And the Manifest publication returns its computed Digest and canonical Location

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario Outline: Reject a Manifest that references an unpublished Blob
    Given an OCI Manifest with a stored config Blob for image "docker-releases/real-image"
    When a client publishes that Manifest with <Descriptor> referencing an unpublished Blob
    Then the Registry rejects the Manifest as invalid without publishing any reference

    Examples:
      | Descriptor |
      | config     |
      | layer      |

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Publish a Manifest that references only published Blobs
    Given an OCI Manifest with a stored config Blob and a stored layer Blob for image "docker-releases/real-image"
    When a client publishes that Manifest at ref "latest"
    Then the Registry publishes the exact Manifest by Tag and computed Digest

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario Outline: Reject an index Manifest with an unpublished, mis-sized or incompatible child descriptor
    Given an OCI Manifest with a stored config Blob for image "docker-releases/real-image"
    And that Manifest is also published at tag "1.0.0"
    When a client publishes an index Manifest whose child descriptor is <Descriptor> at ref "latest"
    Then the Registry rejects the Manifest as invalid without publishing any reference

    Examples:
      | Descriptor  |
      | unpublished |
      | mis-sized   |
      | malformed           |
      | media-type-mismatch |
      | invalid-media-type  |

  @functional-requirement @security @partial @REQ-OCI-001
  Scenario: Bound stored Manifest reads when an oversized document bypasses the V2 upload route
    Given a Manifest document bound of 1 MiB for image "docker-releases/real-image"
    When a client publishes an oversized Manifest through the hosted Native Path route
    Then generic hosted publication may store it but Registry V2 rejects oversized GET and HEAD with typed 413

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario Outline: Reject malformed Manifest document shapes
    Given Registry V2 image "docker-releases/real-image" is ready for Manifest validation
    When a client publishes malformed Manifest shape <Shape> at ref "latest"
    Then the Registry rejects the Manifest as invalid without publishing any reference

    Examples:
      | Shape                |
      | empty                |
      | missing-schema       |
      | missing-descriptors  |
      | non-text-digest     |
      | non-array-layers    |
      | overflow-schema-version |
      | trailing-json      |

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Publish an index Manifest that references a published child Manifest
    Given an OCI Manifest with a stored config Blob for image "docker-releases/real-image"
    And that Manifest is also published at tag "1.0.0"
    When a client publishes an index Manifest referencing that Manifest's Digest at ref "latest"
    Then the Registry publishes the index Manifest with its child Manifest reference

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Download a manifest by ref
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When a client reads that Manifest by Tag and Digest without an Accept preference
    Then GET and HEAD return the stored Manifest representation with consistent metadata
    And GET and HEAD reject absent Manifest refs and other Repository or image scopes

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario: Update a Manifest Tag without changing its previous Digest reference
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When a client publishes a newer Manifest at the same Tag
    Then the Registry publishes the exact Manifest by Tag and computed Digest
    And the previous Digest still returns the original Manifest after Registry restart

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario: Reject a stale Manifest Tag update without publishing its Digest alias
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When a second publisher updates the Tag using a revision superseded by the first publisher
    Then the Registry rejects the stale Tag update with a conflict and preserves the current Manifest
    And the stale publisher's Manifest has no visible Digest reference

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario: Serialize competing Manifest Tag updates against one content revision
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When two publishers concurrently replace that Tag using the same current revision
    Then one replacement wins and the conflicting Manifest has no visible Digest alias

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario: Republish an identical Manifest at its current content revision
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When a client republishes the identical Manifest using its current ETag
    Then the Registry publishes the exact Manifest by Tag and computed Digest
    And the Manifest publication returns its computed Digest and canonical Location

  @functional-requirement @resilience @partial @REQ-OCI-001
  Scenario: Retain a Manifest representation and isolated references across Registry restart
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When the Registry restarts with its existing data
    And a client reads that Manifest by Tag and Digest without an Accept preference
    Then GET and HEAD return the stored Manifest representation with consistent metadata
    And GET and HEAD reject absent Manifest refs and other Repository or image scopes

  @functional-requirement @consistency @partial @REQ-OCI-001
  Scenario: Reject publishing a Manifest under a different Digest
    Given an OCI Manifest with a stored config Blob for image "docker-releases/real-image"
    When a client publishes that Manifest at ref "sha256:0000000000000000000000000000000000000000000000000000000000000000"
    Then the Registry rejects the Manifest Digest and publishes neither Digest reference

  @functional-requirement @partial @REQ-OCI-001
  Scenario Outline: Negotiate the stored Manifest representation without relabelling it
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    When the client requests that Manifest with Accept "<Accept>"
    Then GET and HEAD respond <Status> without relabelling the Manifest

    Examples:
      | Accept                                                            | Status |
      | */*                                                               | 200    |
      | application/*                                                     | 200    |
      | text/plain, application/vnd.oci.image.manifest.v1+json              | 200    |
      | text/plain                                                        | 406    |
      | application/vnd.oci.image.manifest.v1+json;q=0                       | 406    |
      | application/vnd.oci.image.manifest.v1+json;q=0, */*;q=1             | 406    |
      | application/*;q=0, */*;q=1                                         | 406    |
      | application/vnd.oci.image.manifest.v1+json;profile=unknown, */*;q=0 | 406    |

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Page published Tags without exposing Digest aliases or another image
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    And that Manifest is also published at tag "1.0.0"
    When a client traverses the image Tags one per page
    Then the pages contain each Tag once with a bounded continuation and no Digest aliases
    And another Repository or image exposes none of those Tags

  @functional-requirement @partial @REQ-OCI-001
  Scenario: List tags for an image path
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    And that Manifest is also published at tag "1.0.0"
    When the Registry restarts with its existing data
    And a client lists the Tags for that image
    Then the Registry identifies the image and returns only Tags "1.0.0" and "latest"

  @functional-requirement @partial @REQ-OCI-001
  Scenario: List only Docker and OCI Repositories in the Registry V2 catalog
    Given the Registry V2 API has mounted Repository "docker-releases"
    When a client lists the Registry catalog
    Then the catalog lists only Repositories declaring the Registry V2 capability
    And the catalog pages with a bounded continuation

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Delete a published Manifest reference
    Given a published OCI Manifest at tag "latest" for image "docker-releases/real-image"
    And that Manifest is also published at tag "1.0.0"
    When a client deletes the Manifest at tag "1.0.0"
    Then the Registry accepts the removal and keeps the stored Manifest addressable by Digest
    When a client deletes the Manifest at that computed Digest
    Then the Registry accepts the removal of the Digest address
    When the Registry restarts with its existing data
    Then the removed Manifest addresses stay absent while the remaining Tag still serves the Manifest
    And a repeated removal of an absent Manifest reports MANIFEST_UNKNOWN without touching another scope

  @functional-requirement @partial @REQ-OCI-001
  Scenario: Delete a published Blob reference
    Given hosted Repository "docker-releases" stores Blob content "registry-v2-delete-blob" for image "real-image"
    And the same Blob content is stored for Repository "oci-releases" image "real-image"
    When a Docker client deletes that Blob by its SHA-256 Digest
    Then the Registry accepts the removal without reclaiming the stored content
    And the other Repository still serves the same content by Digest
    And a repeated removal of an absent Blob reports BLOB_UNKNOWN without touching another scope
    And a malformed Digest address is rejected as an invalid path
