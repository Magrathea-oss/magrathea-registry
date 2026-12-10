#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
jar="$root/bootstrap-application/target/bootstrap-application-0.1.0-SNAPSHOT-executable.jar"
[[ -r "$jar" ]] || { echo "build the executable first: $jar" >&2; exit 66; }

insecure_registries=$(docker info --format '{{json .RegistryConfig.InsecureRegistryCIDRs}}')
grep -q '127.0.0.0/8' <<< "$insecure_registries" || {
    echo "Docker daemon must already trust loopback HTTP registries; no daemon settings were changed" >&2
    exit 77
}

evidence=$(mktemp -d "$root/acceptance-tests/target/native-docker-oci-XXXXXXXX")
mkdir -m 0700 "$evidence/data" "$evidence/image-context"
printf 'Magrathea Docker/OCI native probe marker\n' > "$evidence/image-context/marker"
printf 'FROM scratch\nCOPY marker /marker\n' > "$evidence/image-context/Dockerfile"
run_id=${evidence##*-}
local_tag="magrathea-native-probe:$run_id"
port=$(python3 - <<'PY'
import socket
s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()
PY
)
docker_ref="127.0.0.1:$port/docker-releases/native-probe:latest"
oci_ref="127.0.0.1:$port/oci-releases/native-probe:latest"
server_pid=
container_id=
cleanup() {
    [[ -z "$container_id" ]] || docker rm -f "$container_id" >/dev/null 2>&1 || true
    docker image rm -f "$docker_ref" "$oci_ref" "$local_tag" >/dev/null 2>&1 || true
    if [[ -n "$server_pid" ]]; then
        kill -TERM "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
}
trap cleanup EXIT

java -jar "$jar" --server.address=127.0.0.1 --server.port="$port" \
    --registry.data-dir="$evidence/data" --logging.level.root=ERROR \
    > "$evidence/registry.log" 2>&1 &
server_pid=$!
for _ in $(seq 1 60); do
    if curl -fsS -D "$evidence/v2-headers.txt" -o /dev/null "http://127.0.0.1:$port/v2/" 2>/dev/null; then break; fi
    sleep 1
done
curl -fsS -D "$evidence/v2-headers.txt" -o /dev/null "http://127.0.0.1:$port/v2/"
docker version --format 'client={{.Client.Version}} server={{.Server.Version}}' > "$evidence/docker-version.txt"
docker build --network=none -t "$local_tag" "$evidence/image-context" \
    > "$evidence/image-build.log" 2>&1

docker tag "$local_tag" "$docker_ref"
docker push "$docker_ref" 2>&1 | tee "$evidence/docker-push.log"
docker image rm -f "$docker_ref" "$local_tag" > "$evidence/docker-local-remove.log"
docker pull "$docker_ref" 2>&1 | tee "$evidence/docker-pull.log"
container_id=$(docker create "$docker_ref" /native-probe)
docker cp "$container_id:/marker" "$evidence/docker-marker"
cmp "$evidence/image-context/marker" "$evidence/docker-marker"
docker rm "$container_id" >/dev/null
container_id=

docker tag "$docker_ref" "$oci_ref"
docker push "$oci_ref" 2>&1 | tee "$evidence/oci-push.log"
docker image rm -f "$docker_ref" "$oci_ref" > "$evidence/oci-local-remove.log"
docker pull "$oci_ref" 2>&1 | tee "$evidence/oci-pull.log"
container_id=$(docker create "$oci_ref" /native-probe)
docker cp "$container_id:/marker" "$evidence/oci-marker"
cmp "$evidence/image-context/marker" "$evidence/oci-marker"
docker rm "$container_id" >/dev/null
container_id=

docker_digest=$(grep -o 'sha256:[0-9a-f]\{64\}' "$evidence/docker-push.log" | tail -1)
oci_digest=$(grep -o 'sha256:[0-9a-f]\{64\}' "$evidence/oci-push.log" | tail -1)
[[ -n "$docker_digest" && "$docker_digest" == "$oci_digest" ]]
printf 'docker-releases-push-pull=PASS\noci-releases-push-pull=PASS\n' > "$evidence/result.txt"
printf 'manifest-digest=%s\nmarker-bytes=identical\n' "$docker_digest" >> "$evidence/result.txt"
sha256sum "$jar" > "$evidence/registry-jar.sha256"
echo "evidence=$evidence"
