#!/usr/bin/env python3
"""Invoke the installed workflow-pack agent-contract validator (no local copy)."""
import subprocess, sys, os

validator = "/home/paperboy/.pi/agent/skills/multi-agent/enforcement/packs/pi-java-multiagent/validators/validate-agent-contracts.py"
root = "/home/paperboy/.pi/agent/skills/multi-agent"
proj = "/home/paperboy/workspace/projects/magrathea/worktrees/registry-slice-002"

cmd = [sys.executable, validator, "--root", root, "--project-root", proj]
print("invoking installed validator:", validator)
r = subprocess.run(cmd, capture_output=True, text=True)
print(r.stdout)
if r.stderr:
    print("stderr:", r.stderr[:2000])
print("exit code:", r.returncode)
sys.exit(r.returncode)
