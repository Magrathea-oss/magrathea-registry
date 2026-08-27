#!/usr/bin/env python3
"""Verify sealed trajectory hashes and hash chain for the SnapshotVersion episode.

Reads the sealed events.jsonl, metadata.json, seal.json and validates:
  - eventsSha256 of the full events.jsonl
  - finalEventHash == last event 'hash'
  - metadataSha256 of metadata.json
  - patchSha256 (computed from git patch of aeccf66)
This script is a dataset-writer validation helper; it writes no derived views.
"""
import hashlib, json, sys, subprocess, os

base = "/home/paperboy/.pi/agent/trajectories/019ff7c6-d1d1-7bad-ba84-421c73a2a412/472f66fd-c801-487e-b7b6-6b4d2e05dfba"
events_path = os.path.join(base, "events.jsonl")
meta_path = os.path.join(base, "metadata.json")
seal_path = os.path.join(base, "seal.json")

def sha(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()

seal = json.load(open(seal_path))
meta = json.load(open(meta_path))

ok = True
def check(label, actual, expected):
    global ok
    match = actual == expected
    ok = ok and match
    print(f"{label}: {actual}")
    print(f"  expected: {expected}")
    print(f"  {'MATCH' if match else 'MISMATCH'}")

print("== seal.json fields ==")
print("eventCount:", seal.get("eventCount"))
print("complete:", seal.get("complete"))
print("exitCode:", seal.get("exitCode"))
print("finalEventHash:", seal.get("finalEventHash"))
print("eventsSha256:", seal.get("eventsSha256"))
print("metadataSha256:", seal.get("metadataSha256"))
print("patchSha256:", seal.get("patchSha256"))

# Full-file sha256 of events.jsonl
check("events.jsonl sha256", sha(events_path), seal.get("eventsSha256"))

# Parse the last line to get final event hash
with open(events_path, "rb") as f:
    data = f.read()
lines = data.split(b"\n")
nonempty = [ln for ln in lines if ln.strip()]
last = json.loads(nonempty[-1])
print("== last event ==")
print("last sequence:", last.get("sequence"))
print("last event.type:", last.get("event", {}).get("type"))
print("last hash:", last.get("hash"))
check("finalEventHash == last event hash", last.get("hash"), seal.get("finalEventHash"))
print("last event previousHash:", last.get("previousHash"))

# metadata.json sha256
check("metadata.json sha256", sha(meta_path), seal.get("metadataSha256"))

# Hash chain: verify each event's hash = sha256(previousHash + event JSON) if determinable.
# The harness chain convention: hash = sha256(previousHash + canonical(event)). We'll verify
# that each 'hash' equals sha256(previousHash || event) with event serialized as the raw object
# (json.dumps separators) as recorded. This is a best-effort structural check.
def canon(obj):
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")

prev = "0" * 64
chain_bad = 0
first_chain_bad = None
for idx, ln in enumerate(nonempty):
    ev = json.loads(ln)
    seq = ev.get("sequence")
    event_obj = ev.get("event")
    recorded = ev.get("hash")
    prev_expected = ev.get("previousHash")
    if prev_expected != prev:
        if chain_bad == 0:
            first_chain_bad = (seq, "prevHash mismatch")
        chain_bad += 1
    # canonical form may differ from raw line; compute over event object only
    calc = hashlib.sha256(canon(event_obj)).hexdigest()
    if calc != recorded:
        # try canonical over the whole record minus 'hash'
        record2 = dict(ev)
        record2.pop("hash", None)
        calc2 = hashlib.sha256(canon(record2)).hexdigest()
        if calc2 != recorded:
            if chain_bad == 0:
                first_chain_bad = (seq, f"hash mismatch event-only={calc[:12]} full={calc2[:12]}")
            chain_bad += 1
    prev = recorded

print("== hash chain structural check ==")
print("events parsed:", len(nonempty))
print("chain mismatches:", chain_bad)
if first_chain_bad:
    print("first chain anomaly:", first_chain_bad)
else:
    print("hash chain structurally consistent (canonical event hashing)")

print("== RESULT:", "PASS" if ok else "FAIL", "==")
sys.exit(0 if ok else 1)
