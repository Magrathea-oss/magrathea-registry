@magrathea-registry @huggingface-hosted
Feature: Hosted Hugging Face repository revision resolve serving

  Business Need:
  As a Hugging Face client
  I want the Registry to resolve a revision of a published model file
  So that hf_hub_download downloads the published file without any Registry-side transformation

  Rules:
  - A hosted Repository serves a published model file at the resolve layout {repository}/{org}/{model}/resolve/{revision}/{path} backed by the Native Path {org}/{model}/files/{path}.
  - A published model file is served unchanged: the read path returns exactly the published bytes.
  - The served response carries the Registry-computed digest in the ETag header and the stored content length in the Content-Length header.
  - The served response carries the revision the client resolved in the X-Repo-Commit header.
  - A model file that is not published returns 404.
  - A revision that is not the default revision returns 404 until the revision projection is implemented.
  - A partial `Range` request against a published model file returns 206 with the exact requested span and the stored total in `Content-Range`, an unsatisfiable range returns 416 with that total, and a malformed range is ignored in favour of the whole file.
  - A Repository that is not mounted returns 404 instead of a server error.

  @functional-requirement @partial @REQ-HF-001
  Scenario: Resolve the default revision and serve a published model file
    Given Repository "huggingface-releases" publishes the model file "magrathea/magrathea-model/files/config.json"
    When a Hugging Face client resolves revision "main" of the model file "config.json" in Repository "huggingface-releases"
    Then the Registry serves the published model file bytes unchanged
    And the Registry reports the model file digest in the ETag header
    And the Registry reports the model file content length
    And the Registry reports the revision in the X-Repo-Commit header
    And a request for a model file that is not published returns 404
    And a request for a revision that is not the default revision returns 404
    And a Repository that is not mounted returns 404 instead of a server error for the resolve layout

  @functional-requirement @partial @REQ-HF-001
  Scenario: Resume a published model file download by byte range
    Given Repository "huggingface-releases" publishes the model file "magrathea/magrathea-model/files/config.json"
    When a Hugging Face client resumes the model file download of "config.json" in Repository "huggingface-releases" from byte 10
    Then the resolve route answers 206 with the range bytes 10-35 of 36
    And the resolve route serves the resumed model file bytes unchanged
    And the resolve route reports the model file digest in the ETag header and the revision in the X-Repo-Commit header
    And the resolve route reports the bounded model file range bytes 10-19 of 36 and the last 5 bytes as separate ranges
    And the resolve route answers an unsatisfiable model file byte range with the stored total
    And the resolve route serves the whole model file when the client resumes without a valid byte range
