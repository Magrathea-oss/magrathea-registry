#!/usr/bin/env python3
"""Assemble the authoritative raw V2 episode JSON from sealed trajectory + computed metrics."""
import json, hashlib, os, sys

BASE = "/home/paperboy/.pi/agent/trajectories/019ff7c6-d1d1-7bad-ba84-421c73a2a412/472f66fd-c801-487e-b7b6-6b4d2e05dfba"
ROOT = "/home/paperboy/workspace/projects/magrathea/worktrees/registry-slice-002"
def sha(path):
    return hashlib.sha256(open(path,"rb").read()).hexdigest()
def size(path):
    return os.path.getsize(path)

meta = json.load(open(os.path.join(BASE,"metadata.json")))
seal = json.load(open(os.path.join(BASE,"seal.json")))
obs = json.load(open("/tmp/obs.json"))
tokens = json.load(open("/tmp/tokens.json"))

events_path = os.path.join(BASE,"events.jsonl")
meta_path = os.path.join(BASE,"metadata.json")
seal_path = os.path.join(BASE,"seal.json")
patch_path = os.path.join(ROOT,"docs/dataset/raw/v2/0004-snapshotversion.patch.diff")
hc_path = os.path.join(ROOT,"docs/dataset/validation/hashcheck.py")
prod_path = os.path.join(ROOT,"registry-domain/src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java")
spec_path = os.path.join(ROOT,"registry-domain/src/test/java/spec/dev/magrathea/registry/domain/SnapshotVersionSpec.java")

episode = {
  "schemaVersion": "2.0",
  "episodeId": "0004-snapshotversion",
  "parentEpisodeId": None,
  "continuationId": None,
  "provenance": {
    "captureMode": "RAW_EVENT_STREAM",
    "promptVersion": meta["promptVersion"],
    "toolRegistryVersion": meta["toolRegistryFingerprint"],
    "initialCommit": meta["initialGit"]["head"],
    "initialTree": meta["initialGit"]["tree"],
    "finalCommit": seal["finalGit"]["head"],
    "finalTree": seal["finalGit"]["tree"],
    "workflow": meta["workflow"],
    "agent": meta["agent"],
    "effectiveModel": f"{meta['modelLock']['provider']}/{meta['modelLock']['model']}",
    "javaspec": {
      "version": "1.0.0-RC4-dev-195937f",
      "commit": "195937f",
      "fingerprint": "72f8d04d85b1f4d96c049c65b218066c1521146bdfd42599baf7742b3fc73635"
    }
  },
  "environment": {
    "os": "linux",
    "javaVersion": "21",
    "buildTool": "Maven (mvnw, javaspec-maven-plugin)",
    "repositoryStatus": "clean isolated Git worktree, branch registry-slice-002",
    "variables": {
      "MULTI_AGENT_WORKFLOW": meta["workflow"],
      "MULTI_AGENT_TRACE_ID": meta["traceId"],
      "MULTI_AGENT_TRACE_EMIT": "1"
    }
  },
  "task": {
    "userRequest": "Implement one pure-domain Java behavior slice: the SnapshotVersion value object (record SnapshotVersion(long buildNumber, Instant deploymentTimestamp) implements Comparable<SnapshotVersion>, deterministic ordering by buildNumber then deploymentTimestamp, nextBuildNumber() = buildNumber + 1L), Spec BDD via javaspec in registry-domain, Java 21, clean isolated worktree registry-slice-002.",
    "requirements": [
      "REQ-MVN-002 Maven SNAPSHOT repository behavior",
      "baseline MAGRT-REG-BASELINE-V0.1-20260819 authorizes SnapshotVersion as a typed value object (docs/baseline-v0.1-receipt.md)"
    ],
    "requirementIds": ["REQ-MVN-002"],
    "scenarioIds": [
      "maven-snapshot: Stage and commit a Timestamped Deployment by validated V-level metadata-as-commit",
      "maven-snapshot: Reject a stale BuildNumber deployment with 409",
      "maven-snapshot: Identical repeated deployment is idempotent",
      "maven-snapshot: Serve V-level metadata from the per-GAV SnapshotState"
    ],
    "allowedFiles": [
      "registry-domain/src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java",
      "registry-domain/src/test/java/spec/dev/magrathea/registry/domain/SnapshotVersionSpec.java"
    ]
  },
  "admission": {
    "decision": "ACCEPTED",
    "reason": "spec-driven javaspec pure-domain slice; RAW_EVENT_STREAM sealed trajectory; launcher fingerprint captured before baseline/edit; describe created the initial spec skeleton; javaspec run --generate was the first creator of the production path with exact 'Generated class skeleton: src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java'; chronological RED (missing production class, exit 1) then GREEN (1 example, 1 passed, exit 0); verification is javaspec (not Cucumber-only); git provenance and file hashes verified against sealed events.",
    "checks": [
      {"name": "agent_is_spec_driven", "status": "PASS", "evidence": "metadata.agent=spec-driven; promptVersion=bdd-java-spec-driven-v11"},
      {"name": "capture_mode", "status": "PASS", "evidence": "metadata.captureMode=RAW_EVENT_STREAM; seal.complete=true exitCode=0 eventCount=186"},
      {"name": "sealed_events_sha256", "status": "PASS", "evidence": "events.jsonl sha256 087431044f2ce9ec8875cc1db5832e85be476128cecf311998c241f4710507a0 == seal.eventsSha256"},
      {"name": "final_event_hash", "status": "PASS", "evidence": "seal.finalEventHash b89cd1a9...fad25c9d == last event hash (sequence 185, process_exit)"},
      {"name": "metadata_sha256", "status": "PASS", "evidence": "metadata.json sha256 34493a9284f1ff488758063e87958dc276effd30cec332181030a8ce24db69c0 == seal.metadataSha256"},
      {"name": "launcher_fingerprint_pre_baseline", "status": "PASS", "evidence": "javaspec.launcher.version=1.0.0-RC4-dev-195937f; jar=/home/paperboy/.m2/repository/io/github/jvmspec/javaspec/1.0.0-RC4-dev-195937f/javaspec-1.0.0-RC4-dev-195937f.jar; sha256=72f8d04d85b1f4d96c049c65b218066c1521146bdfd42599baf7742b3fc73635; captured seq32 before first edit seq85"},
      {"name": "describe_creates_initial_spec", "status": "PASS", "evidence": "seq48 javaspec describe created src/test/java/spec/.../SnapshotVersionSpec.java + SpecSupport; 'No production class was generated'; production path absent (seq10 registry-domain had only pom.xml)"},
      {"name": "run_generate_first_creator", "status": "PASS", "evidence": "seq111 javaspec run --generate reported 'Generated class skeleton: src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java'; RED runs (seq93,105) reported 'No production files were written'"},
      {"name": "javaspec_red_green_evidence", "status": "PASS", "evidence": "RED: missing production class SnapshotVersion, exit 1; generation placeholder compile failure (PENDING_GENERATED_STUB); GREEN: 'Examples: 1 total, 1 passed, 0 failed, 0 broken, 0 skipped, 0 pending', exit 0"},
      {"name": "verification_is_javaspec", "status": "PASS", "evidence": "verification commands are javaspec run / --launcher-fingerprint and git diff --check; no Cucumber-only verification"},
      {"name": "git_provenance", "status": "PASS", "evidence": "baseCommit d1aea39a / baseTree 42c0b5ce; finalCommit aeccf668 / finalTree 94882d87; worktree clean"},
      {"name": "changed_files", "status": "PASS", "evidence": "2 changed files (production SnapshotVersion.java added, spec SnapshotVersionSpec.java added); committed file hashes match handoff pre/post hashes"},
      {"name": "one_behavior_one_example", "status": "PASS", "evidence": "single RED example it_orders_deterministically_by_build_number_then_deployment_timestamp_and_provides_successor; smallest GREEN record change"},
      {"name": "patch_sha_recomputation", "status": "WARN", "evidence": "seal.patchSha256 178ef25a... not independently recomputable under harness shell restrictions (git show yields 63312bbb...); committed-content integrity confirmed via file hashes matching handoff"}
    ]
  },
  "rawObservableEvents": obs,
  "patches": [
    {"path": "docs/dataset/raw/v2/0004-snapshotversion.patch.diff", "sha256": sha(patch_path), "byteSize": size(patch_path), "description": "Git diff for commit aeccf668 (registry-domain SnapshotVersion production + spec)"}
  ],
  "verification": {
    "commands": [
      {"command": "cd registry-domain && ../bin/javaspec --launcher-fingerprint", "exitCode": 0, "summary": "version 1.0.0-RC4-dev-195937f; jar sha256 72f8d04d..."},
      {"command": "cd registry-domain && ../bin/javaspec run --compile --profile java21 --resolve-pom pom.xml --formatter pretty --example it_orders_deterministically_by_build_number_then_deployment_timestamp_and_provides_successor", "exitCode": 1, "summary": "RED: SnapshotVersionSpec describes missing class SnapshotVersion; 'No production files were written'"},
      {"command": "cd registry-domain && ../bin/javaspec run --generate --compile --profile java21 --resolve-pom pom.xml --formatter pretty --example it_orders_deterministically_by_build_number_then_deployment_timestamp_and_provides_successor", "exitCode": 1, "summary": "Generated class skeleton: src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java; placeholder compile failure (PENDING_GENERATED_STUB)"},
      {"command": "cd registry-domain && ../bin/javaspec run --generate --compile --profile java21 --resolve-pom pom.xml --formatter pretty", "exitCode": 0, "summary": "GREEN: Examples: 1 total, 1 passed, 0 failed, 0 broken, 0 skipped, 0 pending; class exists; compiled 2 source files"},
      {"command": "git diff --check", "exitCode": 0, "summary": "clean; no whitespace/conflict markers"}
    ],
    "outcome": "PASSED",
    "evidence": [
      {"path": events_path, "sha256": sha(events_path), "mediaType": "application/x-ndjson", "byteSize": size(events_path), "description": "raw event stream (RED/GREEN evidence)"}
    ]
  },
  "termination": {
    "type": "VERIFIED_SUCCESS",
    "suspectedOwner": "SPEC_DRIVEN",
    "summary": "SnapshotVersion pure-domain value object implemented as Java 21 record via javaspec red-green-refactor; RED missing-production-member then PENDING_GENERATED_STUB resolved by smallest GREEN record change; 1/1 javaspec example passed; committed aeccf668; worktree clean."
  },
  "contextMetrics": {
    "metricCollectionStatus": "PARTIAL",
    "maximumContextTokens": 300000,
    "peakContextTokens": None,
    "totalInputTokens": None,
    "cachedInputTokens": tokens["cacheRead"],
    "outputTokens": tokens["output"],
    "uniqueSourceBytesRead": None,
    "repeatedSourceBytesRead": None,
    "toolOutputBytesPresentedToModel": None,
    "compactionCount": None,
    "iterationCount": None
  },
  "curation": {
    "status": "RAW_UNREVIEWED",
    "reviewers": [],
    "knownIssues": [
      "Independent read-only dataset-curator review run is required before any CURATED_SFT / CURATED_PREFERENCE / EVALUATION_CASE approval.",
      "seal.patchSha256 not independently recomputable under harness shell restrictions; committed-content integrity confirmed via changed-file hashes matching the handoff.",
      "context metrics PARTIAL: only model-side usage tokens and contextWindow captured; source-bytes and compaction/iteration metrics unavailable."
    ],
    "sftEligibility": {"status": "ELIGIBLE_PENDING_CURATOR", "reason": "RAW_EVENT_STREAM, one behavior, complete RED/GREEN, no policy violations observed, prompt/tool/javaspec provenance complete, mechanical schema/hash checks pass; final CURATED_SFT requires a separate dataset-curator review run and persistence overlay."},
    "evaluationEligibility": {"status": "ELIGIBLE_PENDING_CURATOR", "reason": "Replayable javaspec verification present; independent curator review required for evaluation-case approval."}
  },
  "artifacts": [
    {"path": events_path, "sha256": sha(events_path), "mediaType": "application/x-ndjson", "byteSize": size(events_path), "description": "Raw observable event stream (sealed, immutable)"},
    {"path": meta_path, "sha256": sha(meta_path), "mediaType": "application/json", "byteSize": size(meta_path), "description": "Sealed trajectory metadata"},
    {"path": seal_path, "sha256": sha(seal_path), "mediaType": "application/json", "byteSize": size(seal_path), "description": "Sealed trajectory seal"},
    {"path": patch_path, "sha256": sha(patch_path), "mediaType": "text/plain", "byteSize": size(patch_path), "description": "Git patch (commit aeccf668): production + spec"},
    {"path": hc_path, "sha256": sha(hc_path), "mediaType": "text/x-python", "byteSize": size(hc_path), "description": "Dataset-writer validation helper (seal/hash checks)"}
  ],
  "resumeCapsule": {
    "currentCommit": "aeccf6682ce51c3288274a43a1ae17bfea286c84",
    "currentTree": "94882d876069377a39c08fd80406e5967bdccc46",
    "requirementIds": ["REQ-MVN-002"],
    "scenarioIds": ["maven-snapshot scenarios (4): staging/commit, stale BuildNumber 409, idempotent redeploy, V-level metadata"],
    "currentBehavior": "SnapshotVersion value object: record(long buildNumber, Instant deploymentTimestamp) implements Comparable<SnapshotVersion>; compareTo orders by buildNumber then deploymentTimestamp; nextBuildNumber() returns buildNumber + 1L",
    "owningAgent": "spec-driven",
    "fileHashes": [
      {"path": "registry-domain/src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java", "sha256": sha(prod_path), "byteSize": size(prod_path)},
      {"path": "registry-domain/src/test/java/spec/dev/magrathea/registry/domain/SnapshotVersionSpec.java", "sha256": sha(spec_path), "byteSize": size(spec_path)}
    ],
    "lastVerifiedResult": "javaspec GREEN: Examples: 1 total, 1 passed, 0 failed, 0 broken, 0 skipped, 0 pending (exit 0); git diff --check clean; worktree clean",
    "lastFailureOrStop": "None (VERIFIED_SUCCESS)",
    "unresolvedWork": [
      "Independent dataset-curator review of this raw episode (SFT/preference/evaluation approval)",
      "requirements-quality-reviewer baseline-conformance gate for the slice"
    ],
    "allowedFiles": [
      "registry-domain/src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java",
      "registry-domain/src/test/java/spec/dev/magrathea/registry/domain/SnapshotVersionSpec.java"
    ],
    "javaspecFingerprint": "version 1.0.0-RC4-dev-195937f; jar sha256 72f8d04d85b1f4d96c049c65b218066c1521146bdfd42599baf7742b3fc73635",
    "nextPermittedAction": "Delegate sealed raw episode to dataset-curator for independent review; then run requirements-quality-reviewer baseline gate."
  }
}

out = os.path.join(ROOT, "docs/dataset/raw/v2/0004-snapshotversion.episode.json")
json.dump(episode, open(out,"w"), indent=2, ensure_ascii=False)
out_sha = hashlib.sha256(open(out,"rb").read()).hexdigest()
print("wrote:", out)
print("episode sha256:", out_sha)
print("episode bytes:", os.path.getsize(out))
print("observable events:", len(episode["rawObservableEvents"]))
