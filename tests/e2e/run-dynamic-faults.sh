#!/usr/bin/env bash
# Linux CI only. Creates a disposable Fabric server in a clean checkout.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
target="$root/fabric/fabric-26.1"
test_dir="$root/tests/e2e"
run="$target/run"
if [[ -e "$run" && ( ! -d "$run" || -n "$(find "$run" -mindepth 1 -maxdepth 1 -print -quit)" ) ]]; then
  echo "Refusing to overwrite existing run directory: $run" >&2
  exit 64
fi
export QQ_WS_PORT=8080 QQ_RCON_PORT=25575 QQ_JDWP_PORT=5007
export QQ_RCON_PASSWORD=queqiao-e2e QQ_ALLOW_THREAD_SUSPEND=1
for port in 25565 "$QQ_WS_PORT" "$QQ_RCON_PORT" "$QQ_JDWP_PORT"; do
  if (echo >"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "Port already in use: $port" >&2
    exit 65
  fi
done
mkdir -p "$run/config/QueQiao"
printf 'eula=true\n' > "$run/eula.txt"
cat > "$run/server.properties" <<EOF
online-mode=false
server-ip=127.0.0.1
server-port=25565
motd=QueQiao fault probe
level-type=minecraft\:flat
generate-structures=false
spawn-monsters=false
spawn-npcs=false
spawn-animals=false
view-distance=4
simulation-distance=4
enable-rcon=true
rcon.port=$QQ_RCON_PORT
rcon.password=$QQ_RCON_PASSWORD
EOF
printf 'command:\n  enable: true\n' > "$run/config/QueQiao/config.yml"
pid=''
cleanup() {
  if [[ -n "$pid" ]]; then
    # Only signal the process group started below.
    kill -TERM -- "-$pid" 2>/dev/null || true
    sleep 3
    kill -KILL -- "-$pid" 2>/dev/null || true
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
log="$run/fault-server.log"
export QQ_FAULT_SERVER_LOG="$log"
(cd "$target"; exec setsid bash gradlew --no-daemon --no-configuration-cache --console=plain \
  -I "$test_dir/fault-jdwp.init.gradle" -PqqFaultJdwpPort="$QQ_JDWP_PORT" runServer) >"$log" 2>&1 &
pid=$!
ready=0
for ((i=0; i<300; i++)); do
  if grep -q 'Done (' "$log" && (echo >"/dev/tcp/127.0.0.1/$QQ_WS_PORT") 2>/dev/null; then
    ready=1
    break
  fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 2
done
if [[ "$ready" != 1 ]]; then
  tail -100 "$log" >&2
  exit 66
fi
node "$test_dir/dynamic-faults.js"
