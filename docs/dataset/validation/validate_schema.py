#!/usr/bin/env python3
"""Validate the derived V2 episode against the workflow-owned episode schema."""
import json, sys, os

schema_path = "/home/paperboy/.pi/agent/skills/multi-agent/schemas/bdd-java-episode-v2.schema.json"
episode_path = "/home/paperboy/workspace/projects/magrathea/worktrees/registry-slice-002/docs/dataset/raw/v2/0004-snapshotversion.episode.json"

schema = json.load(open(schema_path))
episode = json.load(open(episode_path))

from jsonschema import Draft202012Validator
v = Draft202012Validator(schema)
errors = sorted(v.iter_errors(episode), key=lambda e: list(e.path))
if errors:
    print("SCHEMA VALIDATION: FAIL")
    for e in errors:
        print("-", "/".join(str(x) for x in e.path) or "$", ":", e.message)
    sys.exit(1)
print("SCHEMA VALIDATION: PASS")
print("schema id:", schema.get("$id"))
print("episode id:", episode.get("episodeId"))
print("schemaVersion:", episode.get("schemaVersion"))
print("observableEvents:", len(episode.get("rawObservableEvents", [])))
sys.exit(0)
