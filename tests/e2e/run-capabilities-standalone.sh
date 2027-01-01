#!/usr/bin/env bash
# Spigot and Velocity have no runServer task. Use the exact built plugin in a
# separate loopback-only test directory on an Actions runner.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
loader="$1"
version="$2"
case "$loader" in spigot|velocity) ;; *) exit 64 ;; esac
mod=$(tr -d '\r\n' < "$ROOT/version.txt")
plugin="$ROOT/QueQiao-jar/$mod/QueQiao-$loader+$version-$mod.jar"
test -s "$plugin"
work=$(mktemp -d)
log="$ROOT/$loader/$loader-$version/run/capability-server.log"
mkdir -p "$(dirname "$log")" "$work/plugins/QueQiao"
cp "$plugin" "$work/plugins/QueQiao.jar"
pid=
cleanup() {
  if [[ -n "$pid" ]]; then
    kill -TERM "$pid" 2>/dev/null || true
    for _ in $(seq 1 30); do
      if ! kill -0 "$pid" 2>/dev/null; then break; fi
      sleep 1
    done
    kill -KILL "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
download() {
  curl -q -fsSL --retry 2 --max-time 180 "$1" -o "$2"
  echo "$3  $2" | sha256sum -c -
}
if [[ "$loader" == spigot ]]; then
  mkdir "$work/buildtools"
  (
    cd "$work/buildtools"
    download https://hub.spigotmc.org/jenkins/job/BuildTools/203/artifact/target/BuildTools.jar BuildTools.jar \
      6b3bf3238be93f5fbb34312cf3451e749247689aa1936d705c4531b5533e5a5f
    java -Xmx2G -jar BuildTools.jar --rev "$version"
    python3 - <<'PY'
import json, re
from pathlib import Path
v=json.loads(Path("BuildData/info.json").read_text())["minecraftVersion"]
assert re.fullmatch(r"26\.1(?:\.\d+)?",v),v
jar=Path(f"spigot-{v}.jar")
assert jar.is_file() and jar.stat().st_size
PY
    actual=$(python3 -c 'import json; print(json.load(open("BuildData/info.json"))["minecraftVersion"])')
    cp "spigot-$actual.jar" ../server.jar
  )
  printf 'eula=true\n' > "$work/eula.txt"
  cat > "$work/server.properties" <<'PROPS'
server-ip=127.0.0.1
server-port=25565
online-mode=false
level-type=minecraft\:flat
generate-structures=false
spawn-monsters=false
spawn-npcs=false
spawn-animals=false
view-distance=4
simulation-distance=4
enable-rcon=false
PROPS
  args=(nogui)
else
  hash=846411d2d0560fed0f23496ffb89681be528d2c0650ecdcf21724d2d7bd9c1ee
  download "https://fill-data.papermc.io/v1/objects/$hash/velocity-4.1.1-24.jar" "$work/server.jar" "$hash"
  python3 - "$work" <<'PY'
import sys,zipfile,re
from pathlib import Path
root=Path(sys.argv[1])
with zipfile.ZipFile(root/"server.jar") as jar:
    config=jar.read("default-velocity.toml").decode()
config=config.replace('0.0.0.0:25565','127.0.0.1:25565').replace("online-mode = true","online-mode = false")
config=re.sub(r"\[servers\][\s\S]*?\[advanced\]", "[servers]\ntry = []\n[forced-hosts]\n[advanced]", config)
assert 'bind = "127.0.0.1:25565"' in config
(root/"velocity.toml").write_text(config)
PY
  args=()
fi
printf 'command:\n  enable: true\n' > "$work/plugins/QueQiao/config.yml"
cd "$work"
java -Xmx1G -jar server.jar "${args[@]}" > "$log" 2>&1 &
pid=$!
ready=false
for _ in $(seq 1 150); do
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  if (echo > /dev/tcp/127.0.0.1/8080) 2>/dev/null; then ready=true; break; fi
  sleep 2
done
if [[ "$ready" != true ]]; then tail -40 "$log"; exit 1; fi
node "$ROOT/tests/e2e/capabilities-check.js" "$loader" 8080
