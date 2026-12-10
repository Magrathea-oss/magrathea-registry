#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
JAR="$ROOT/bootstrap-application/target/bootstrap-application-0.1.0-SNAPSHOT-executable.jar"
FIXTURE="$ROOT/acceptance-tests/src/test/resources/pacman/magrathea-pacman-fixture-1.0.0-1-any.pkg.tar.zst"
EVIDENCE_DIR="${REGISTRY_PACMAN_EVIDENCE_DIR:-$ROOT/acceptance-tests/target/native-pacman-generated-release}"
mkdir -p "$EVIDENCE_DIR"
LOG="$EVIDENCE_DIR/native-pacman-generated-release.log"
TMP=$(mktemp -d /tmp/registry-pacman-generated-release.XXXXXX)
PORT=${REGISTRY_PACMAN_PROBE_PORT:-18474}
PORT_B=${REGISTRY_PACMAN_SECOND_PORT:-18476}
SERVER_PID=
SERVER_A_PID=
SERVER_B_PID=
PROXY_PID=
REPO_ADD_PID=
PUBLICATION_PID=
PUBLICATION_A_PID=
PUBLICATION_B_PID=

exec > >(tee "$LOG") 2>&1

cleanup() {
  if [[ -n "$PUBLICATION_A_PID" ]]; then
    kill "$PUBLICATION_A_PID" 2>/dev/null || true
    wait "$PUBLICATION_A_PID" 2>/dev/null || true
  fi
  if [[ -n "$PUBLICATION_B_PID" ]]; then
    kill "$PUBLICATION_B_PID" 2>/dev/null || true
    wait "$PUBLICATION_B_PID" 2>/dev/null || true
  fi
  if [[ -n "$SERVER_A_PID" ]]; then
    kill "$SERVER_A_PID" 2>/dev/null || true
    wait "$SERVER_A_PID" 2>/dev/null || true
  fi
  if [[ -n "$SERVER_B_PID" ]]; then
    kill "$SERVER_B_PID" 2>/dev/null || true
    wait "$SERVER_B_PID" 2>/dev/null || true
  fi
  if [[ -n "$PUBLICATION_PID" ]]; then
    kill "$PUBLICATION_PID" 2>/dev/null || true
    wait "$PUBLICATION_PID" 2>/dev/null || true
  fi
  if [[ -n "$REPO_ADD_PID" ]]; then
    kill -9 "$REPO_ADD_PID" 2>/dev/null || true
    wait "$REPO_ADD_PID" 2>/dev/null || true
  fi
  if [[ -n "$PROXY_PID" ]]; then
    kill "$PROXY_PID" 2>/dev/null || true
    wait "$PROXY_PID" 2>/dev/null || true
  fi
  if [[ -n "$SERVER_PID" ]]; then
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  if [[ -d "$TMP/signing-home" ]]; then
    gpgconf --homedir "$TMP/signing-home" --kill gpg-agent >/dev/null 2>&1 || true
  fi
  if [[ -d "$TMP/client/keyring" ]]; then
    gpgconf --homedir "$TMP/client/keyring" --kill gpg-agent >/dev/null 2>&1 || true
  fi
  chmod -R u+rwX "$TMP" 2>/dev/null || true
  rm -rf "$TMP"
}
trap cleanup EXIT

for command in java gpg gpgconf curl pacman pacman-key repo-add unshare sha256sum python3; do
  command -v "$command" >/dev/null || { echo "required command is absent: $command"; exit 1; }
done
REPO_ADD=$(command -v repo-add)
PACMAN_VERSION=$(pacman --version 2>&1 | sed -n 's/.*Pacman v\([0-9.]*\).*/\1/p')
EXPECTED_PACMAN_VERSION=${REGISTRY_PACMAN_EXPECTED_VERSION:-7.1.0}
if [[ "$PACMAN_VERSION" != "$EXPECTED_PACMAN_VERSION" ]]; then
  echo "expected Pacman $EXPECTED_PACMAN_VERSION, found ${PACMAN_VERSION:-unknown}"
  exit 1
fi
printf 'PACMAN_VERSION=%s\n' "$PACMAN_VERSION"
test -f "$JAR"
test -f "$FIXTURE"

mkdir -p "$TMP/data" "$TMP/signing-home" "$TMP/client/db" "$TMP/client/cache" \
  "$TMP/client/root" "$TMP/client/keyring"
chmod 700 "$TMP/signing-home" "$TMP/client/keyring"

gpg --homedir "$TMP/signing-home" --batch --passphrase '' \
  --quick-generate-key 'Registry Pacman Generated Release Probe <pacman-generated@invalid>' \
  ed25519 sign 0 >/dev/null 2>&1
FPR=$(gpg --homedir "$TMP/signing-home" --with-colons --fingerprint \
  --list-secret-keys 'pacman-generated@invalid' | awk -F: '$1=="fpr" {print $10; exit}')
test -n "$FPR"
gpg --homedir "$TMP/signing-home" --armor --export "$FPR" > "$TMP/publisher.asc"

start_registry() {
  local log_file=$1
  local metadata_executable=${2:-}
  local listen_port=${3:-$PORT}
  local -a optional_args=()
  if [[ -n "$metadata_executable" ]]; then
    optional_args+=("--registry.pacman.repo-add.executable=$metadata_executable")
  fi
  java -jar "$JAR" --server.address=127.0.0.1 --server.port="$listen_port" \
    --registry.data-dir="$TMP/data" --spring.main.banner-mode=off --logging.level.root=ERROR \
    --registry.pacman.signing.gpg.home="$TMP/signing-home" \
    --registry.pacman.signing.gpg.key-id="$FPR" \
    --registry.pacman.supported-architectures=x86_64,aarch64 "${optional_args[@]}" >"$log_file" 2>&1 &
  SERVER_PID=$!
  for _ in $(seq 1 60); do
    local code
    code=$(curl -sS -o /dev/null -w '%{http_code}' \
      "http://127.0.0.1:$listen_port/pacman-releases/os/x86_64/not-published" 2>/dev/null || true)
    if [[ "$code" == 404 ]]; then
      return 0
    fi
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then
      cat "$log_file"
      return 1
    fi
    sleep 1
  done
  echo "Registry did not become ready on 127.0.0.1:$listen_port"
  cat "$log_file"
  return 1
}

stop_registry() {
  kill "$SERVER_PID"
  wait "$SERVER_PID" || true
  SERVER_PID=
}

write_synthetic_package() {
  local destination=$1
  local package_name=$2
  local payload_marker=${3:-$package_name}
  local payload_size=${4:-0}
  python3 - "$destination" "$package_name" "$payload_marker" "$payload_size" <<'PY'
import io
import os
from pathlib import Path
import sys
import tarfile
import zstandard

destination = Path(sys.argv[1])
name = sys.argv[2]
payload_marker = sys.argv[3]
payload_size = int(sys.argv[4])
pkginfo = (chr(10).join([
    f"pkgname = {name}",
    f"pkgbase = {name}",
    "pkgver = 1.0.0-1",
    "pkgdesc = Pacman native publication probe",
    "url = https://invalid.example/",
    "builddate = 1792300000",
    "packager = Registry Probe <probe@invalid>",
    f"size = {payload_size if payload_size else 64}",
    "arch = x86_64",
    "license = MIT",
]) + chr(10)).encode()
payload = (f"payload for {payload_marker}" + chr(10)).encode() + os.urandom(payload_size)
tar_bytes = io.BytesIO()
with tarfile.open(fileobj=tar_bytes, mode="w", format=tarfile.USTAR_FORMAT) as archive:
    for path, content in (
        (".PKGINFO", pkginfo),
        (f"usr/share/magrathea/{name}.txt", payload),
    ):
        entry = tarfile.TarInfo(path)
        entry.size = len(content)
        entry.mode = 0o644
        entry.mtime = 1792300000
        archive.addfile(entry, io.BytesIO(content))
destination.write_bytes(zstandard.ZstdCompressor(level=3).compress(tar_bytes.getvalue()))
PY
}

write_pausing_repo_add() {
  local destination=$1
  local ready_marker=$2
  local gate_file=$3
  cat > "$destination" <<EOF
#!/usr/bin/env bash
set -euo pipefail
"$REPO_ADD" "\$@"
touch "$ready_marker"
while [[ ! -f "$gate_file" ]]; do sleep 0.05; done
EOF
  chmod 700 "$destination"
}

PACKAGE_NAME=$(basename "$FIXTURE")
BASE_URL="http://127.0.0.1:$PORT/pacman-releases"
start_registry "$EVIDENCE_DIR/registry-first-start.log"

UPLOAD_STATUS=$(curl -sS -o "$TMP/upload-response" -w '%{http_code}' \
  -X POST --data-binary "@$FIXTURE" \
  -H 'Content-Type: application/octet-stream' \
  -H 'Content-Disposition: attachment; filename="publisher-choice.pkg.tar.zst"' \
  "http://127.0.0.1:$PORT/repository/pacman-releases/packages")
if [[ "$UPLOAD_STATUS" != 201 ]]; then
  echo "package-only publication returned $UPLOAD_STATUS"
  cat "$TMP/upload-response"
  exit 1
fi

curl -fsS "$BASE_URL/os/x86_64/$PACKAGE_NAME" -o "$TMP/served-package"
curl -fsS "$BASE_URL/os/x86_64/$PACKAGE_NAME.sig" -o "$TMP/served-package.sig"
curl -fsS "$BASE_URL/os/x86_64/pacman-releases.db" -o "$TMP/repository.db"
curl -fsS "$BASE_URL/os/x86_64/pacman-releases.db.sig" -o "$TMP/repository.db.sig"
curl -fsS "$BASE_URL/os/x86_64/pacman-releases.files" -o "$TMP/repository.files"
curl -fsS "$BASE_URL/os/x86_64/pacman-releases.files.sig" -o "$TMP/repository.files.sig"
cmp "$FIXTURE" "$TMP/served-package"

RANGE_STATUS=$(curl -sS -o "$TMP/database-range" -w '%{http_code}' \
  -H 'Range: bytes=0-31' "$BASE_URL/os/x86_64/pacman-releases.db")
[[ "$RANGE_STATUS" == 206 ]]
head -c 32 "$TMP/repository.db" > "$TMP/expected-range"
cmp "$TMP/expected-range" "$TMP/database-range"

cat > "$TMP/client/pacman.conf" <<EOF
[options]
Architecture = x86_64
DBPath = $TMP/client/db/
CacheDir = $TMP/client/cache/
GPGDir = $TMP/client/keyring/
LogFile = $TMP/client/pacman.log
RootDir = $TMP/client/root/
SigLevel = Required
LocalFileSigLevel = Required

[pacman-releases]
Server = $BASE_URL/os/\$arch
EOF

unshare -r --map-root-user pacman-key --gpgdir "$TMP/client/keyring" --init
unshare -r --map-root-user pacman-key --gpgdir "$TMP/client/keyring" --add "$TMP/publisher.asc"
printf 'y\n' | unshare -r --map-root-user pacman-key --gpgdir "$TMP/client/keyring" --lsign-key "$FPR"

stop_registry
start_registry "$EVIDENCE_DIR/registry-restart.log"
curl -fsS "$BASE_URL/os/x86_64/$PACKAGE_NAME" -o "$TMP/restarted-package"
curl -fsS "$BASE_URL/os/x86_64/$PACKAGE_NAME.sig" -o "$TMP/restarted-package.sig"
cmp "$FIXTURE" "$TMP/restarted-package"
cmp "$TMP/served-package.sig" "$TMP/restarted-package.sig"

unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -Syy --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -Fy --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -Fl magrathea-pacman-fixture
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -S magrathea-pacman-fixture --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -Ql magrathea-pacman-fixture

mkdir -p "$TMP/client/aarch64-db" "$TMP/client/aarch64-cache" "$TMP/client/aarch64-root"
cat > "$TMP/client/aarch64-pacman.conf" <<EOF
[options]
Architecture = aarch64
DBPath = $TMP/client/aarch64-db/
CacheDir = $TMP/client/aarch64-cache/
GPGDir = $TMP/client/keyring/
LogFile = $TMP/client/aarch64-pacman.log
RootDir = $TMP/client/aarch64-root/
SigLevel = Required
LocalFileSigLevel = Required

[pacman-releases]
Server = $BASE_URL/os/\$arch
EOF
unshare -r --map-root-user pacman --config "$TMP/client/aarch64-pacman.conf" -Syy --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/aarch64-pacman.conf" -Fy --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/aarch64-pacman.conf" \
  -Fl magrathea-pacman-fixture > "$TMP/aarch64-files"
grep -q 'registry-probe-marker.txt' "$TMP/aarch64-files"
unshare -r --map-root-user pacman --config "$TMP/client/aarch64-pacman.conf" \
  -S magrathea-pacman-fixture --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/aarch64-pacman.conf" \
  -Ql magrathea-pacman-fixture > "$TMP/aarch64-installed-files"
grep -q 'registry-probe-marker.txt' "$TMP/aarch64-installed-files"
printf 'AARCH64_CLIENT_ANY_ALIAS=PACMAN_VERIFIED_AND_INSTALLED\n'

mkdir -p "$TMP/client/generation-db" "$TMP/client/generation-cache" "$TMP/client/generation-root"
PROXY_PORT=${REGISTRY_PACMAN_PROXY_PORT:-18475}
write_synthetic_package "$TMP/generation-race.pkg.tar.zst" magrathea-generation-probe
cat > "$TMP/client/generation-pacman.conf" <<EOF
[options]
Architecture = x86_64
DBPath = $TMP/client/generation-db/
CacheDir = $TMP/client/generation-cache/
GPGDir = $TMP/client/keyring/
LogFile = $TMP/client/generation-pacman.log
RootDir = $TMP/client/generation-root/
SigLevel = Required
LocalFileSigLevel = Required

[pacman-releases]
Server = http://127.0.0.1:$PROXY_PORT/pacman-releases/os/\$arch
EOF
PROXY_RESULT="$TMP/generation-switch-result"
python3 "$ROOT/acceptance-tests/scripts/native-pacman-generation-switch-proxy.py" \
  --port "$PROXY_PORT" --upstream "http://127.0.0.1:$PORT" \
  --publication-url "http://127.0.0.1:$PORT/repository/pacman-releases/packages" \
  --package "$TMP/generation-race.pkg.tar.zst" --result-file "$PROXY_RESULT" \
  >"$EVIDENCE_DIR/generation-switch-proxy.log" 2>&1 &
PROXY_PID=$!
for _ in $(seq 1 30); do
  PROXY_READY=$(curl -sS -o /dev/null -w '%{http_code}' \
    "http://127.0.0.1:$PROXY_PORT/pacman-releases/os/x86_64/not-published" 2>/dev/null || true)
  [[ "$PROXY_READY" == 404 ]] && break
  sleep 1
done
[[ "${PROXY_READY:-}" == 404 ]]
set +e
unshare -r --map-root-user pacman --config "$TMP/client/generation-pacman.conf" -Syy --noconfirm \
  >"$TMP/cross-generation-pacman.log" 2>&1
CROSS_GENERATION_STATUS=$?
set -e
cat "$TMP/cross-generation-pacman.log"
if [[ "$CROSS_GENERATION_STATUS" == 0 ]]; then
  echo "Pacman accepted a database and detached signature from different release generations"
  exit 1
fi
[[ -f "$PROXY_RESULT" ]]
[[ "$(head -n 1 "$PROXY_RESULT")" == 201 ]]
grep -qiE 'signature|firma|PGP|invalid|corrupt' "$TMP/cross-generation-pacman.log" || {
  echo "Pacman failed to refresh for a reason other than signature verification"
  exit 1
}
curl -fsS "$BASE_URL/os/x86_64/pacman-releases.db" -o "$TMP/current-after-cross-generation-switch.db"
if cmp -s "$TMP/repository.db" "$TMP/current-after-cross-generation-switch.db"; then
  echo "the proxy did not switch the Registry to a different release generation"
  exit 1
fi
kill "$PROXY_PID" 2>/dev/null || true
wait "$PROXY_PID" 2>/dev/null || true
PROXY_PID=
printf 'CROSS_GENERATION_DB_SIGNATURE_MISMATCH=PACMAN_REJECTED\n'

cp "$TMP/current-after-cross-generation-switch.db" "$TMP/current-before-metadata-crash.db"
write_synthetic_package "$TMP/crash-probe.pkg.tar.zst" magrathea-crash-probe
stop_registry
cat > "$TMP/repo-add-pause" <<EOF
#!/usr/bin/env bash
set -euo pipefail
echo \$\$ > "$TMP/repo-add-wrapper.pid"
"$REPO_ADD" "\$@"
touch "$TMP/repo-add-generated"
exec sleep 600
EOF
chmod 700 "$TMP/repo-add-pause"
start_registry "$EVIDENCE_DIR/registry-crash-window.log" "$TMP/repo-add-pause"
curl -sS -o "$TMP/crash-publication-response" -w '%{http_code}' \
  -X POST --data-binary "@$TMP/crash-probe.pkg.tar.zst" \
  -H 'Content-Type: application/octet-stream' \
  "http://127.0.0.1:$PORT/repository/pacman-releases/packages" \
  >"$TMP/crash-publication-status" 2>"$TMP/crash-publication-stderr" &
PUBLICATION_PID=$!
for _ in $(seq 1 180); do
  [[ -f "$TMP/repo-add-generated" ]] && break
  if ! kill -0 "$SERVER_PID" 2>/dev/null; then
    cat "$EVIDENCE_DIR/registry-crash-window.log"
    exit 1
  fi
  sleep 1
done
if [[ ! -f "$TMP/repo-add-generated" ]]; then
  echo "repo-add crash-window wrapper did not reach generated metadata"
  cat "$EVIDENCE_DIR/registry-crash-window.log"
  exit 1
fi
REPO_ADD_PID=$(cat "$TMP/repo-add-wrapper.pid")
kill -9 "$SERVER_PID" 2>/dev/null || true
wait "$SERVER_PID" 2>/dev/null || true
SERVER_PID=
kill -9 "$REPO_ADD_PID" 2>/dev/null || true
wait "$REPO_ADD_PID" 2>/dev/null || true
REPO_ADD_PID=
kill "$PUBLICATION_PID" 2>/dev/null || true
wait "$PUBLICATION_PID" 2>/dev/null || true
PUBLICATION_PID=
start_registry "$EVIDENCE_DIR/registry-after-metadata-crash.log"
curl -fsS "$BASE_URL/os/x86_64/pacman-releases.db" -o "$TMP/current-after-metadata-crash.db"
cmp "$TMP/current-before-metadata-crash.db" "$TMP/current-after-metadata-crash.db"
CRASH_PACKAGE_STATUS=$(curl -sS -o /dev/null -w '%{http_code}' \
  "$BASE_URL/os/x86_64/magrathea-crash-probe-1.0.0-1-x86_64.pkg.tar.zst")
[[ "$CRASH_PACKAGE_STATUS" == 404 ]]
if find "$TMP/data/pacman-metadata-work" -mindepth 1 -maxdepth 1 -type d \
    -name 'generation-*' -print -quit | grep -q .; then
  echo "abandoned metadata generation workspace survived startup recovery"
  exit 1
fi
printf 'CRASH_AFTER_REPO_ADD_BEFORE_POINTER_SWITCH=OLD_RELEASE_PRESERVED_AND_WORKSPACE_RECOVERED\n'

write_synthetic_package "$TMP/process-race-a.pkg.tar.zst" magrathea-process-race-a
write_synthetic_package "$TMP/process-race-b.pkg.tar.zst" magrathea-process-race-b
PROCESS_GATE="$TMP/process-race-gate"
write_pausing_repo_add "$TMP/repo-add-process-a" "$TMP/process-a-ready" "$PROCESS_GATE"
write_pausing_repo_add "$TMP/repo-add-process-b" "$TMP/process-b-ready" "$PROCESS_GATE"
stop_registry
start_registry "$EVIDENCE_DIR/registry-process-a.log" "$TMP/repo-add-process-a" "$PORT"
SERVER_A_PID=$SERVER_PID
SERVER_PID=
start_registry "$EVIDENCE_DIR/registry-process-b.log" "$TMP/repo-add-process-b" "$PORT_B"
SERVER_B_PID=$SERVER_PID
SERVER_PID=
curl -sS -o "$TMP/process-a-response" -w '%{http_code}' \
  -X POST --data-binary "@$TMP/process-race-a.pkg.tar.zst" \
  -H 'Content-Type: application/octet-stream' \
  "http://127.0.0.1:$PORT/repository/pacman-releases/packages" \
  >"$TMP/process-a-status" 2>"$TMP/process-a-stderr" &
PUBLICATION_A_PID=$!
curl -sS -o "$TMP/process-b-response" -w '%{http_code}' \
  -X POST --data-binary "@$TMP/process-race-b.pkg.tar.zst" \
  -H 'Content-Type: application/octet-stream' \
  "http://127.0.0.1:$PORT_B/repository/pacman-releases/packages" \
  >"$TMP/process-b-status" 2>"$TMP/process-b-stderr" &
PUBLICATION_B_PID=$!
for _ in $(seq 1 180); do
  [[ -f "$TMP/process-a-ready" && -f "$TMP/process-b-ready" ]] && break
  if ! kill -0 "$SERVER_A_PID" 2>/dev/null || ! kill -0 "$SERVER_B_PID" 2>/dev/null; then
    cat "$EVIDENCE_DIR/registry-process-a.log" "$EVIDENCE_DIR/registry-process-b.log"
    exit 1
  fi
  sleep 1
done
if [[ ! -f "$TMP/process-a-ready" || ! -f "$TMP/process-b-ready" ]]; then
  echo "cross-process publishers did not both reach the pre-commit barrier"
  exit 1
fi
touch "$PROCESS_GATE"
set +e
wait "$PUBLICATION_A_PID"
CROSS_PROCESS_A_CURL_STATUS=$?
wait "$PUBLICATION_B_PID"
CROSS_PROCESS_B_CURL_STATUS=$?
set -e
PUBLICATION_A_PID=
PUBLICATION_B_PID=
[[ "$CROSS_PROCESS_A_CURL_STATUS" == 0 && "$CROSS_PROCESS_B_CURL_STATUS" == 0 ]]
PROCESS_A_STATUS=$(cat "$TMP/process-a-status")
PROCESS_B_STATUS=$(cat "$TMP/process-b-status")
if [[ ! ( "$PROCESS_A_STATUS" == 201 && "$PROCESS_B_STATUS" == 409 ) \
    && ! ( "$PROCESS_A_STATUS" == 409 && "$PROCESS_B_STATUS" == 201 ) ]]; then
  echo "cross-process publishers returned unexpected statuses: $PROCESS_A_STATUS, $PROCESS_B_STATUS"
  cat "$TMP/process-a-response" "$TMP/process-b-response"
  exit 1
fi
if [[ "$PROCESS_A_STATUS" == 409 ]]; then
  grep -q 'PUBLICATION_CONFLICT' "$TMP/process-a-response"
else
  grep -q 'PUBLICATION_CONFLICT' "$TMP/process-b-response"
fi
kill "$SERVER_A_PID" 2>/dev/null || true
wait "$SERVER_A_PID" 2>/dev/null || true
SERVER_A_PID=
kill "$SERVER_B_PID" 2>/dev/null || true
wait "$SERVER_B_PID" 2>/dev/null || true
SERVER_B_PID=
start_registry "$EVIDENCE_DIR/registry-after-process-race.log"
DIGEST_A=$(sha256sum "$TMP/process-race-a.pkg.tar.zst" | awk '{print $1}')
DIGEST_B=$(sha256sum "$TMP/process-race-b.pkg.tar.zst" | awk '{print $1}')
for digest in "$DIGEST_A" "$DIGEST_B"; do
  [[ -f "$TMP/data/release-candidates/$digest.json" ]]
  [[ -f "$TMP/data/blobs/$digest" ]]
done
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -Syy --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" \
  -Sl > "$TMP/process-race-repository-list"
if [[ "$PROCESS_A_STATUS" == 201 ]]; then
  grep -q 'magrathea-process-race-a' "$TMP/process-race-repository-list"
  ! grep -q 'magrathea-process-race-b' "$TMP/process-race-repository-list"
else
  grep -q 'magrathea-process-race-b' "$TMP/process-race-repository-list"
  ! grep -q 'magrathea-process-race-a' "$TMP/process-race-repository-list"
fi
printf 'CROSS_PROCESS_PUBLICATION_RACE=ONE_COMPLETE_WINNER_BOTH_CANDIDATES_RETAINED\n'

write_synthetic_package "$TMP/candidate-lock-a.pkg.tar.zst" magrathea-candidate-lock writer-a 2097152
write_synthetic_package "$TMP/candidate-lock-b.pkg.tar.zst" magrathea-candidate-lock writer-b 2097152
stop_registry
start_registry "$EVIDENCE_DIR/registry-candidate-a.log" "" "$PORT"
SERVER_A_PID=$SERVER_PID
SERVER_PID=
start_registry "$EVIDENCE_DIR/registry-candidate-b.log" "" "$PORT_B"
SERVER_B_PID=$SERVER_PID
SERVER_PID=
curl --limit-rate 1024k -sS -o "$TMP/candidate-a-response" -w '%{http_code}' \
  -X POST --data-binary "@$TMP/candidate-lock-a.pkg.tar.zst" \
  -H 'Content-Type: application/octet-stream' \
  "http://127.0.0.1:$PORT/repository/pacman-releases/packages" \
  >"$TMP/candidate-a-status" 2>"$TMP/candidate-a-stderr" &
CANDIDATE_A_PID=$!
curl --limit-rate 1024k -sS -o "$TMP/candidate-b-response" -w '%{http_code}' \
  -X POST --data-binary "@$TMP/candidate-lock-b.pkg.tar.zst" \
  -H 'Content-Type: application/octet-stream' \
  "http://127.0.0.1:$PORT_B/repository/pacman-releases/packages" \
  >"$TMP/candidate-b-status" 2>"$TMP/candidate-b-stderr" &
CANDIDATE_B_PID=$!
set +e
wait "$CANDIDATE_A_PID"
CANDIDATE_A_CURL_STATUS=$?
wait "$CANDIDATE_B_PID"
CANDIDATE_B_CURL_STATUS=$?
set -e
CANDIDATE_A_PID=
CANDIDATE_B_PID=
if [[ "$CANDIDATE_A_CURL_STATUS" != 0 || "$CANDIDATE_B_CURL_STATUS" != 0 ]]; then
  echo "cross-process candidate curl failed: $CANDIDATE_A_CURL_STATUS, $CANDIDATE_B_CURL_STATUS"
  cat "$TMP/candidate-a-status" "$TMP/candidate-a-stderr" \
    "$TMP/candidate-b-status" "$TMP/candidate-b-stderr"
  cat "$EVIDENCE_DIR/registry-candidate-a.log" "$EVIDENCE_DIR/registry-candidate-b.log"
  exit 1
fi
CANDIDATE_A_STATUS=$(cat "$TMP/candidate-a-status")
CANDIDATE_B_STATUS=$(cat "$TMP/candidate-b-status")
if [[ ! ( "$CANDIDATE_A_STATUS" == 201 && "$CANDIDATE_B_STATUS" == 409 ) \
    && ! ( "$CANDIDATE_A_STATUS" == 409 && "$CANDIDATE_B_STATUS" == 201 ) ]]; then
  echo "cross-process candidate submissions returned unexpected statuses: $CANDIDATE_A_STATUS, $CANDIDATE_B_STATUS"
  cat "$TMP/candidate-a-response" "$TMP/candidate-b-response"
  exit 1
fi
if [[ "$CANDIDATE_A_STATUS" == 201 ]]; then
  WINNING_CANDIDATE="$TMP/candidate-lock-a.pkg.tar.zst"
  LOSING_CANDIDATE="$TMP/candidate-lock-b.pkg.tar.zst"
  grep -q 'PACKAGE_CONFLICT' "$TMP/candidate-b-response"
else
  WINNING_CANDIDATE="$TMP/candidate-lock-b.pkg.tar.zst"
  LOSING_CANDIDATE="$TMP/candidate-lock-a.pkg.tar.zst"
  grep -q 'PACKAGE_CONFLICT' "$TMP/candidate-a-response"
fi
WINNING_CANDIDATE_DIGEST=$(sha256sum "$WINNING_CANDIDATE" | awk '{print $1}')
LOSING_CANDIDATE_DIGEST=$(sha256sum "$LOSING_CANDIDATE" | awk '{print $1}')
[[ -f "$TMP/data/release-candidates/$WINNING_CANDIDATE_DIGEST.json" ]]
[[ -f "$TMP/data/blobs/$WINNING_CANDIDATE_DIGEST" ]]
[[ ! -e "$TMP/data/release-candidates/$LOSING_CANDIDATE_DIGEST.json" ]]
[[ ! -e "$TMP/data/blobs/$LOSING_CANDIDATE_DIGEST" ]]
kill "$SERVER_A_PID" 2>/dev/null || true
wait "$SERVER_A_PID" 2>/dev/null || true
SERVER_A_PID=
kill "$SERVER_B_PID" 2>/dev/null || true
wait "$SERVER_B_PID" 2>/dev/null || true
SERVER_B_PID=
LEGACY_KEYS_FILE="$TMP/legacy-candidate-keys"
python3 - "$TMP/data" "$LEGACY_KEYS_FILE" <<'PY'
import hashlib
import json
from pathlib import Path
import sys

root = Path(sys.argv[1])
identity_dir = root / "release-candidates" / "identity"
legacy_keys = []
for path in list(identity_dir.glob("*.json")):
    document = json.loads(path.read_text())
    repository = document.pop("repositoryId", None)
    if repository is None:
        continue
    name = document["packageName"]
    version = document["packageVersion"]
    architecture = document["architecture"]
    legacy_key = hashlib.sha256(f"{name}\n{version}\n{architecture}\n".encode()).hexdigest()
    document["identityKey"] = legacy_key
    legacy_path = identity_dir / f"{legacy_key}.json"
    if legacy_path.exists():
        raise SystemExit(f"legacy identity key collision: {legacy_key}")
    legacy_path.write_text(json.dumps(document, separators=(",", ":")) + "\n")
    path.unlink()
    legacy_keys.append(legacy_key)
if not legacy_keys:
    raise SystemExit("no scoped Pacman identity indexes were available for migration qualification")
Path(sys.argv[2]).write_text("\n".join(legacy_keys) + "\n")
print(f"legacy-index-count={len(legacy_keys)}")
PY
start_migration_registry() {
  local log_file=$1
  local listen_port=$2
  java -jar "$JAR" --server.address=127.0.0.1 --server.port="$listen_port" \
    --registry.data-dir="$TMP/data" --spring.main.banner-mode=off --logging.level.root=ERROR \
    --registry.pacman.signing.gpg.home="$TMP/signing-home" \
    --registry.pacman.signing.gpg.key-id="$FPR" \
    --registry.pacman.supported-architectures=x86_64,aarch64 \
    --registry.pacman.legacy-candidate-repository-id=pacman-releases >"$log_file" 2>&1 &
  SERVER_PID=$!
}
start_migration_registry "$EVIDENCE_DIR/registry-migration-a.log" "$PORT"
SERVER_A_PID=$SERVER_PID
SERVER_PID=
start_migration_registry "$EVIDENCE_DIR/registry-migration-b.log" "$PORT_B"
SERVER_B_PID=$SERVER_PID
SERVER_PID=
MIGRATION_READY=false
for _ in $(seq 1 60); do
  MIGRATION_A_STATUS=$(curl -sS -o /dev/null -w '%{http_code}' \
    "http://127.0.0.1:$PORT/pacman-releases/os/x86_64/not-published" 2>/dev/null || true)
  MIGRATION_B_STATUS=$(curl -sS -o /dev/null -w '%{http_code}' \
    "http://127.0.0.1:$PORT_B/pacman-releases/os/x86_64/not-published" 2>/dev/null || true)
  if [[ "$MIGRATION_A_STATUS" == 404 && "$MIGRATION_B_STATUS" == 404 ]]; then
    MIGRATION_READY=true
    break
  fi
  if ! kill -0 "$SERVER_A_PID" 2>/dev/null || ! kill -0 "$SERVER_B_PID" 2>/dev/null; then
    cat "$EVIDENCE_DIR/registry-migration-a.log" "$EVIDENCE_DIR/registry-migration-b.log"
    exit 1
  fi
  sleep 1
done
if [[ "$MIGRATION_READY" != true ]]; then
  echo "Registry processes did not both start after legacy candidate-index migration"
  cat "$EVIDENCE_DIR/registry-migration-a.log" "$EVIDENCE_DIR/registry-migration-b.log"
  exit 1
fi
python3 - "$TMP/data" "$LEGACY_KEYS_FILE" <<'PY'
import hashlib
import json
from pathlib import Path
import sys

root = Path(sys.argv[1])
identity_dir = root / "release-candidates" / "identity"
legacy_keys = Path(sys.argv[2]).read_text().splitlines()
for legacy_key in legacy_keys:
    if (identity_dir / f"{legacy_key}.json").exists():
        raise SystemExit(f"legacy identity index was not removed: {legacy_key}")
scoped = [json.loads(path.read_text()) for path in identity_dir.glob("*.json")]
if len(scoped) != len(legacy_keys):
    raise SystemExit(f"expected {len(legacy_keys)} migrated indexes, found {len(scoped)}")
for document in scoped:
    repository = document.get("repositoryId")
    if repository != "pacman-releases":
        raise SystemExit("a migrated index has the wrong Repository scope")
    canonical = (f"{len(repository)}:{repository}\n{document['packageName']}\n"
        f"{document['packageVersion']}\n{document['architecture']}\n")
    scoped_key = hashlib.sha256(canonical.encode()).hexdigest()
    if document.get("identityKey") != scoped_key:
        raise SystemExit(f"migrated index has an incorrect scoped key: {scoped_key}")
    candidate = document["candidateId"].removeprefix("sha256:")
    if not (root / "release-candidates" / f"{candidate}.json").is_file():
        raise SystemExit(f"migrated candidate document is missing: {candidate}")
    if not (root / "blobs" / candidate).is_file():
        raise SystemExit(f"migrated candidate Blob is missing: {candidate}")
print(f"migrated-index-count={len(legacy_keys)}")
PY
kill "$SERVER_A_PID" 2>/dev/null || true
wait "$SERVER_A_PID" 2>/dev/null || true
SERVER_A_PID=
kill "$SERVER_B_PID" 2>/dev/null || true
wait "$SERVER_B_PID" 2>/dev/null || true
SERVER_B_PID=
start_registry "$EVIDENCE_DIR/registry-after-candidate-race.log"
curl -fsS "$BASE_URL/os/x86_64/magrathea-candidate-lock-1.0.0-1-x86_64.pkg.tar.zst" \
  -o "$TMP/candidate-lock-served.pkg.tar.zst"
cmp "$WINNING_CANDIDATE" "$TMP/candidate-lock-served.pkg.tar.zst"
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" -Syy --noconfirm
unshare -r --map-root-user pacman --config "$TMP/client/pacman.conf" \
  -Sl > "$TMP/candidate-race-repository-list"
grep -q 'magrathea-candidate-lock' "$TMP/candidate-race-repository-list"
printf 'CROSS_PROCESS_CANDIDATE_IDENTITY_RACE=ONE_CANDIDATE_AND_BLOB_RETAINED\n'
printf 'CROSS_PROCESS_LEGACY_CANDIDATE_MIGRATION=ALL_INDEXES_SCOPED\n'

printf 'SIGNING_FINGERPRINT=%s\n' "$FPR"
printf 'UPLOAD_STATUS=%s\n' "$UPLOAD_STATUS"
printf 'PACKAGE_PATH=os/any/%s\n' "$PACKAGE_NAME"
printf 'CLIENT_PACKAGE_PATH=os/x86_64/%s\n' "$PACKAGE_NAME"
printf 'PACKAGE_AND_SIGNATURE_ALIAS=BYTE_IDENTICAL\n'
printf 'CURRENT_RELEASE_AFTER_RESTART=PERSISTED\n'
printf 'PACKAGE_DATABASE_FILE_LIST_SIGNATURES=PACMAN_VERIFIED\n'
printf 'JAR_SHA256='
sha256sum "$JAR" | awk '{print $1}'
printf 'PACKAGE_SHA256='
sha256sum "$FIXTURE" | awk '{print $1}'
printf 'NATIVE_GENERATED_RELEASE_PROBE=PASS\n'
