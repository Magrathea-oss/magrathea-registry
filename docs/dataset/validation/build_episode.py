#!/usr/bin/env python3
"""Build the authoritative raw V2 episode JSON for the SnapshotVersion slice.

Reads the sealed trajectory (events.jsonl, metadata.json, seal.json), computes
compact observable-event summaries and token metrics, and writes:
  docs/dataset/raw/v2/<NNN>-snapshotversion.episode.json  (authoritative raw episode)
plus supporting artifacts (patch.diff) already derived from git.
This is RAW_UNREVIEWED; independent dataset-curator review is required for any
SFT/preference/evaluation approval. No derived training view is created here.
"""
import hashlib, json, os, subprocess, sys

BASE = "/home/paperboy/.pi/agent/trajectories/019ff7c6-d1d1-7bad-ba84-421c73a2a412/472f66fd-c801-487e-b7b6-6b4d2e05dfba"
ROOT = "/home/paperboy/workspace/projects/magrathea/worktrees/registry-slice-002"

def sha(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()
def size(path):
    return os.path.getsize(path)

events_path = os.path.join(BASE, "events.jsonl")
meta_path = os.path.join(BASE, "metadata.json")
seal_path = os.path.join(BASE, "seal.json")

meta = json.load(open(meta_path))
seal = json.load(open(seal_path))

# ---- token metrics from captured usage records ----
output_sum = 0
total_sum = 0
cache_read_sum = 0
cache_write_sum = 0
with open(events_path, "r") as f:
    for ln in f:
        ln = ln.strip()
        if not ln:
            continue
        ev = json.loads(ln)
        msg = ev.get("event", {}).get("message")
        if isinstance(msg, dict):
            usage = msg.get("usage")
            if isinstance(usage, dict):
                output_sum += usage.get("output") or 0
                total_sum += usage.get("totalTokens") or 0
                cache_read_sum += usage.get("cacheRead") or 0
                cache_write_sum += usage.get("cacheWrite") or 0

# ---- compact observable events ----
obs = []
with open(events_path, "r") as f:
    for ln in f:
        ln = ln.strip()
        if not ln:
            continue
        ev = json.loads(ln)
        seq = ev.get("sequence")
        etype = ev.get("event", {}).get("type")
        summary = ""
        evobj = ev.get("event")
        if etype in ("process_stderr", "process_exit", "agent_start", "turn_start", "turn_end", "agent_end"):
            if etype == "process_stderr":
                t = evobj.get("text", "")[:120]
                summary = f"stderr: {t}" if t else "stderr"
            else:
                summary = etype
        elif etype == "message_end":
            m = evobj.get("message") or {}
            role = m.get("role")
            if role == "user":
                c = m.get("content") or []
                texts = [x.get("text","") for x in c if isinstance(x, dict) and x.get("type")=="text"]
                summary = ("user: " + texts[0][:120].replace("\n"," ")) if texts else "user message"
            elif role == "assistant":
                c = m.get("content") or []
                tools = [x.get("name","?") for x in c if isinstance(x, dict) and x.get("type")=="toolCall"]
                texts = [x.get("text","") for x in c if isinstance(x, dict) and x.get("type")=="text"]
                summary = "assistant: " + ("tools=" + ",".join(tools) if tools else "") + (" " + texts[0][:80].replace("\n"," ") if texts else "")
            elif role == "toolResult":
                tn = m.get("toolName")
                c = m.get("content") or []
                texts = [x.get("text","") for x in c if isinstance(x, dict)]
                body = (texts[0][:180].replace("\n"," ") if texts else "")
                summary = f"toolResult({tn}): {body}" if tn else f"toolResult: {body}"
            else:
                summary = f"message_end role={role}"
        elif etype == "tool_execution_start":
            summary = f"tool_start {evobj.get('toolName')}: {json.dumps(evobj.get('args') or {}, separators=(',',':'))[:180]}"
        elif etype == "tool_execution_end":
            tn = evobj.get("toolName")
            r = evobj.get("result") or {}
            texts = r.get("content") or []
            body = (texts[0].get("text","")[:180].replace("\n"," ") if texts and isinstance(texts[0], dict) else "")
            err = " (isError)" if r.get("isError") else ""
            summary = f"tool_end({tn}){err}: {body}"
        else:
            summary = etype
        obs.append({
            "sequence": seq,
            "eventType": etype,
            "summary": summary[:240],
        })

# ---- changed file hashes / sizes ----
prod = os.path.join(ROOT, "registry-domain/src/main/java/dev/magrathea/registry/domain/SnapshotVersion.java")
spec = os.path.join(ROOT, "registry-domain/src/test/java/spec/dev/magrathea/registry/domain/SnapshotVersionSpec.java")

# ---- external artifact references ----
artifacts = [
    {"path": events_path, "sha256": sha(events_path), "mediaType": "application/x-ndjson", "byteSize": size(events_path), "description": "Raw observable event stream (sealed, immutable)"},
    {"path": meta_path, "sha256": sha(meta_path), "mediaType": "application/json", "byteSize": size(meta_path), "description": "Sealed trajectory metadata"},
    {"path": seal_path, "sha256": sha(seal_path), "mediaType": "application/json", "byteSize": size(seal_path), "description": "Sealed trajectory seal"},
    {"path": os.path.join(ROOT, "docs/dataset/raw/v2/0004-snapshotversion.patch.diff"), "sha256": None, "mediaType": "text/plain", "byteSize": None, "description": "Git patch (commit aeccf66) — production + spec"},
    {"path": os.path.join(ROOT, "docs/dataset/validation/hashcheck.py"), "sha256": None, "mediaType": "text/x-python", "byteSize": None, "description": "Dataset-writer validation helper (seal/hash/chain checks)"},
]

# compute patch artifact hashes/sizes (created separately)
patch_path = os.path.join(ROOT, "docs/dataset/raw/v2/0004-snapshotversion.patch.diff")
hc_path = os.path.join(ROOT, "docs/dataset/validation/hashcheck.py")
artifacts[3]["sha256"] = sha(patch_path); artifacts[3]["byteSize"] = size(patch_path)
artifacts[4]["sha256"] = sha(hc_path); artifacts[4]["byteSize"] = size(hc_path)

print("outputTokens sum:", output_sum)
print("totalTokens sum:", total_sum)
print("cacheRead sum:", cache_read_sum)
print("cacheWrite sum:", cache_write_sum)
print("events compacted:", len(obs))
print("artifacts:", [(a['path'].split('/')[-1], a['sha256'], a['byteSize']) for a in artifacts])

json.dump(obs, open("/tmp/obs.json","w"), separators=(",",":"), ensure_ascii=False)
json.dump({"output": output_sum, "total": total_sum, "cacheRead": cache_read_sum, "cacheWrite": cache_write_sum}, open("/tmp/tokens.json","w"))
print("done")
