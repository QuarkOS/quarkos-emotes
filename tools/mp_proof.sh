#!/usr/bin/env bash
# Parent-only live proof: tools/mp_proof.sh fabric|forge 1.21.1|1.21.11 OUT [sync|late|vanilla] [PORT]
# sync: modded server, viewer joins, then actor plays wave and bigdance.
# late: modded server, actor loops bigdance, then viewer joins and catches the phase.
# vanilla: official Mojang server (no mod), one modded client plays locally and is not kicked.
# life: modded server, actor respawns, changes dimension, reconnects, and both clients reload.
set -euo pipefail
loader=${1:?loader required}; version=${2:?version required}; destination=${3:?output directory required}
mode=${4:-sync}; port=${5:-25599}
export MP_TIMEOUT_SCALE=${MP_TIMEOUT_SCALE:-3}
[[ $MP_TIMEOUT_SCALE =~ ^[1-9][0-9]*$ ]] || { echo 'MP_TIMEOUT_SCALE must be a positive integer' >&2; exit 2; }
[[ $loader == fabric || $loader == forge ]] || { echo 'loader must be fabric or forge' >&2; exit 2; }
[[ $version == 1.21.1 || $version == 1.21.11 ]] || { echo 'unsupported version' >&2; exit 2; }
[[ $mode == sync || $mode == vanilla || $mode == late || $mode == life ]] || { echo 'mode must be sync, late, vanilla, or life' >&2; exit 2; }
[[ $port =~ ^[0-9]+$ ]] && ((port > 0 && port < 65536)) || { echo 'invalid port' >&2; exit 2; }
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
mkdir -p "$destination"
out=$(cd "$destination" && pwd)
# A fresh evidence directory prevents stale logs/screenshots from satisfying checks.
[[ ! -e $out/server.log && ! -e $out/actor.log ]] || { echo 'use a fresh output directory' >&2; exit 2; }
for cmd in xvfb-run timeout setsid rg python3 java; do command -v "$cmd" >/dev/null; done
prefix=":$version"; [[ $loader == fabric ]] || prefix=":forge:$version"
common=(--no-daemon --console=plain -Dorg.gradle.jvmargs=-Xmx1024m -PgameMemory=1024M)
pids=(); server_pid=; viewer_pid=; actor_pid=; temp_cache_dir=
stop_server() {
    if [[ -n $server_pid ]]; then
        printf 'stop\n' >&3 || true
        for ((i=0;i<20*MP_TIMEOUT_SCALE;i++)); do kill -0 "$server_pid" 2>/dev/null || break; sleep 1; done
        if kill -0 "$server_pid" 2>/dev/null; then
            kill -TERM -- "-$server_pid" 2>/dev/null || true
            sleep 1
            kill -KILL -- "-$server_pid" 2>/dev/null || true
        fi
        wait "$server_pid" 2>/dev/null || true
        server_pid=
    fi
}
cleanup() {
    trap - EXIT INT TERM
    stop_server
    for pid in "${pids[@]}"; do kill -TERM -- "-$pid" 2>/dev/null || true; done
    for pid in "${pids[@]}"; do kill -KILL -- "-$pid" 2>/dev/null || true; done
    for pid in "${pids[@]}"; do wait "$pid" 2>/dev/null || true; done
    for instance in server actor viewer; do
        if [[ -d $out/run-$instance/logs ]]; then mkdir -p "$out/logs-$instance"; cp -a "$out/run-$instance/logs/." "$out/logs-$instance/"; fi
    done
    rm -f "$out/server.stdin"
    [[ -z $temp_cache_dir ]] || rm -rf "$temp_cache_dir"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
for instance in server actor viewer; do
    mkdir -p "$out/run-$instance" "$out/shots-$instance" "$out/cache-$instance"
    seed="$root/run/options.txt"
    [[ ! -f $seed ]] || cp "$seed" "$out/run-$instance/options.txt"
    python3 - "$out/run-$instance/options.txt" <<'PY'
from pathlib import Path
import sys
p=Path(sys.argv[1]); lines=p.read_text().splitlines() if p.exists() else []
settings=dict(onboardAccessibility='false',pauseOnLostFocus='false',enableVsync='false',maxFps='30',renderDistance='6',simulationDistance='6',guiScale='2',mipmapLevels='0',narrator='0',fullscreen='false')
lines=[line for line in lines if line.split(':',1)[0] not in settings]
p.write_text('\n'.join(lines+[f'{k}:{v}' for k,v in settings.items()])+'\n')
PY
done
await_log() {
    local log=$1 pattern=$2 pid=$3 limit=$(($4 * MP_TIMEOUT_SCALE))
    for ((i=0;i<limit;i++)); do
        if [[ -f $log ]] && rg -q "$pattern" "$log"; then return; fi
        if ! kill -0 "$pid" 2>/dev/null; then tail -60 "$log"; return 1; fi
        sleep 1
    done
    echo "timeout waiting for $pattern in $log" >&2; tail -60 "$log"; return 1
}
mkfifo "$out/server.stdin"
exec 3<>"$out/server.stdin"
start_modded_server() {
    # Separate project caches avoid Gradle's whole-build lock while the JavaExec tasks run.
    local clean=false; [[ $mode == life ]] && clean=true
    setsid timeout "$((900 * MP_TIMEOUT_SCALE))" ./gradlew "${common[@]}" --project-cache-dir "$out/cache-server" "$prefix:runServer" \
        "-PrunDir=$out/run-server" "-Pport=$port" -PserverHarness=true -PdisableServer=false "-PcleanNames=$clean" \
        <"$out/server.stdin" >"$out/server.log" 2>&1 &
    server_pid=$!; pids+=("$server_pid")
    await_log "$out/server.log" 'Done \(' "$server_pid" 360
}
start_vanilla_server() {
    local cache_dir=""
    if [[ -n ${XDG_CACHE_HOME:-} && ${XDG_CACHE_HOME} == /* ]]; then
        cache_dir="${XDG_CACHE_HOME%/}/quarkos-emotes/mc-server"
    elif [[ -n ${HOME:-} && ${HOME} == /* ]]; then
        cache_dir="${HOME%/}/.cache/quarkos-emotes/mc-server"
    else
        cache_dir=$(mktemp -d)
        chmod 0700 "$cache_dir"
        temp_cache_dir="$cache_dir"
    fi
    local cache="$cache_dir/mc-server-$version.jar" dir="$out/vanilla-server"
    python3 - "$version" "$cache_dir" "$cache" <<'PY'
import hashlib, json, os, re, stat, sys, tempfile, urllib.request

version, cache_dir, dest = sys.argv[1], sys.argv[2], sys.argv[3]
sidecar = dest + ".sha1"
uid = os.geteuid()
SHA1_RE = re.compile(r"^[0-9a-f]{40}$")
MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

def fail(msg):
    print(f"vanilla server cache error: {msg}", file=sys.stderr)
    sys.exit(1)

def ensure_private_dir(path):
    parent = os.path.dirname(path)
    if parent and os.path.islink(parent):
        fail(f"refusing symlinked cache parent: {parent}")
    if os.path.islink(path):
        fail(f"refusing symlinked cache directory: {path}")
    os.makedirs(path, mode=0o700, exist_ok=True)
    st = os.lstat(path)
    if not stat.S_ISDIR(st.st_mode):
        fail(f"cache path is not a directory: {path}")
    if st.st_uid != uid:
        fail(f"cache directory not owned by current user: {path}")
    os.chmod(path, 0o700)
    st = os.lstat(path)
    if (st.st_mode & 0o777) != 0o700:
        fail(f"failed to enforce 0700 permissions on cache directory: {path}")

def check_owned_regular_file(path):
    st = os.lstat(path)
    if stat.S_ISLNK(st.st_mode) or not stat.S_ISREG(st.st_mode):
        fail(f"refusing non-regular file or symlink: {path}")
    if st.st_uid != uid:
        fail(f"file not owned by current user: {path}")

def sha1_file(path):
    check_owned_regular_file(path)
    h = hashlib.sha1()
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        f = os.fdopen(fd, "rb")
    except Exception:
        os.close(fd)
        raise
    with f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()

def read_sidecar(path):
    check_owned_regular_file(path)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    try:
        f = os.fdopen(fd, "r", encoding="ascii")
    except Exception:
        os.close(fd)
        raise
    with f:
        digest = f.read().strip().lower()
    if not SHA1_RE.match(digest):
        fail(f"malformed SHA-1 sidecar: {path}")
    return digest

def write_sidecar_atomic(path, digest):
    if os.path.lexists(path):
        check_owned_regular_file(path)
    tmp_path = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="ascii", dir=cache_dir,
            prefix=f".mc-server-{version}-", suffix=".sha1.tmp", delete=False
        ) as tmp:
            tmp_path = tmp.name
            tmp.write(digest + "\n")
            tmp.flush()
        os.replace(tmp_path, path)
        tmp_path = None
    finally:
        if tmp_path and os.path.exists(tmp_path):
            os.unlink(tmp_path)

def fetch_server_meta():
    with urllib.request.urlopen(MANIFEST_URL, timeout=90) as resp:
        manifest = json.load(resp)
    meta_url = next((v["url"] for v in manifest["versions"] if v["id"] == version), None)
    if not meta_url:
        fail(f"version {version} not found in Mojang manifest")
    with urllib.request.urlopen(meta_url, timeout=90) as resp:
        meta = json.load(resp)
    server = meta["downloads"]["server"]
    url = server["url"]
    expected = str(server["sha1"]).strip().lower()
    if not url.startswith("https://"):
        fail(f"refusing non-HTTPS server download URL: {url}")
    if not SHA1_RE.match(expected):
        fail(f"invalid Mojang SHA-1 digest for {version}: {expected}")
    return url, expected

ensure_private_dir(cache_dir)

if os.path.lexists(dest):
    actual = sha1_file(dest)
    if os.path.lexists(sidecar):
        expected = read_sidecar(sidecar)
        if actual != expected:
            fail(f"cached JAR SHA-1 mismatch for {dest}: expected {expected}, got {actual}")
    else:
        _, expected = fetch_server_meta()
        if actual != expected:
            fail(f"cached JAR SHA-1 mismatch for {dest}: expected {expected}, got {actual}")
        write_sidecar_atomic(sidecar, expected)
else:
    url, expected = fetch_server_meta()
    print("downloading", url, flush=True)
    tmp_path = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="wb", dir=cache_dir,
            prefix=f".mc-server-{version}-", suffix=".jar.tmp", delete=False
        ) as tmp:
            tmp_path = tmp.name
            h = hashlib.sha1()
            with urllib.request.urlopen(url, timeout=90) as resp:
                for chunk in iter(lambda: resp.read(65536), b""):
                    tmp.write(chunk)
                    h.update(chunk)
            tmp.flush()
        actual = h.hexdigest()
        if actual != expected:
            fail(f"downloaded JAR SHA-1 mismatch: expected {expected}, got {actual}")
        write_sidecar_atomic(sidecar, expected)
        os.replace(tmp_path, dest)
        tmp_path = None
    finally:
        if tmp_path and os.path.exists(tmp_path):
            os.unlink(tmp_path)
PY
    [[ ! -L $cache && -f $cache && -O $cache ]] || { echo "refusing unverified or non-owned server jar: $cache" >&2; return 1; }
    mkdir -p "$dir"
    printf 'eula=true\n' > "$dir/eula.txt"
    cat > "$dir/server.properties" <<EOF
online-mode=false
enforce-secure-profile=false
prevent-proxy-connections=false
server-ip=127.0.0.1
server-port=$port
level-type=minecraft:flat
gamemode=creative
force-gamemode=true
difficulty=peaceful
max-tick-time=-1
spawn-protection=0
view-distance=6
simulation-distance=6
max-players=4
enable-status=true
white-list=false
motd=QuarkOS vanilla proof
EOF
    setsid timeout "$((900 * MP_TIMEOUT_SCALE))" bash -c 'cd "$1" && exec java -Xmx1024M -jar "$2" nogui' _ "$dir" "$cache" \
        <"$out/server.stdin" >"$out/server.log" 2>&1 &
    server_pid=$!; pids+=("$server_pid")
}
start_client() {
    local role=$1 username=$2 vanilla=$3 late=${4:-false} life=false
    [[ $mode == life ]] && life=true
    local width=1280 height=720 screen='1280x720x24'
    # The lifecycle viewer frames are also the clean multiplayer store shot.
    if [[ $mode == life && $role == viewer ]]; then width=1920; height=1080; screen='1920x1080x24'; fi
    # runServer has already compiled runtime + proof + resources. Keep those
    # shared outputs immutable while live JVMs load classes from them.
    # Vanilla mode has no modded server, so the client compiles itself.
    local reuse=()
    if [[ $mode != vanilla ]]; then
        reuse=(-x "$prefix:compileJava" -x "$prefix:compileProofJava"
               -x "$prefix:processResources" -x "$prefix:processProofResources"
               -x "$prefix:stonecutterGenerate")
    fi
    setsid timeout "$((480 * MP_TIMEOUT_SCALE))" xvfb-run -a -s "-screen 0 $screen" ./gradlew "${common[@]}" \
        --project-cache-dir "$out/cache-$role" "${reuse[@]}" "$prefix:runClient" "-PrunDir=$out/run-$role" \
        "-PjoinServer=127.0.0.1:$port" "-Pusername=$username" "-Prole=$role" "-Pvanilla=$vanilla" "-Plate=$late" "-Plife=$life" \
        "-Pshots=$out/shots-$role" -PguiScale=2 "-Pwidth=$width" "-Pheight=$height" >"$out/$role.log" 2>&1 &
    client_pid=$!; pids+=("$client_pid")
}
if [[ $mode == vanilla ]]; then
    start_vanilla_server
    await_log "$out/server.log" 'Done \(' "$server_pid" 360
else
    start_modded_server
fi
if [[ $mode == sync ]]; then
    start_client viewer B false false; viewer_pid=$client_pid
    await_log "$out/viewer.log" 'EMOTE_MP joined role=viewer' "$viewer_pid" 360
    start_client actor A false false; actor_pid=$client_pid
    await_log "$out/actor.log" 'EMOTE_MP_SUMMARY' "$actor_pid" 420
    wait "$actor_pid"
    await_log "$out/viewer.log" 'EMOTE_MP_SUMMARY' "$viewer_pid" 90
    wait "$viewer_pid"
elif [[ $mode == late ]]; then
    start_client actor A false true; actor_pid=$client_pid
    await_log "$out/actor.log" 'EMOTE_MP sent id=quarkos_emotes:bigdance' "$actor_pid" 420
    sleep 6
    start_client viewer B false true; viewer_pid=$client_pid
    await_log "$out/viewer.log" 'EMOTE_MP_SUMMARY' "$viewer_pid" 420
    wait "$viewer_pid"
    await_log "$out/actor.log" 'EMOTE_MP_SUMMARY' "$actor_pid" 180
    wait "$actor_pid"
elif [[ $mode == life ]]; then
    start_client viewer B false false; viewer_pid=$client_pid
    await_log "$out/viewer.log" 'EMOTE_MP joined role=viewer' "$viewer_pid" 360
    start_client actor A false false; actor_pid=$client_pid
    await_log "$out/actor.log" 'EMOTE_MP_SUMMARY' "$actor_pid" 900
    wait "$actor_pid"
    await_log "$out/viewer.log" 'EMOTE_MP_SUMMARY' "$viewer_pid" 180
    wait "$viewer_pid"
else
    start_client actor A true false; actor_pid=$client_pid
    await_log "$out/actor.log" 'EMOTE_MP_SUMMARY' "$actor_pid" 420
    wait "$actor_pid"
fi
stop_server
rg 'EMOTE_MP_SUMMARY|EMOTE_MP vanilla|EMOTE_SERVER|EMOTE_REMOTE' "$out"/*.log || true
python3 tools/check_mp_proof.py "$out" "$mode"
