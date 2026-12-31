#!/usr/bin/env bash
# Linux CI only. Creates a disposable server in a clean checkout.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
selected="${1:-fabric/fabric-26.1}"
case "$selected" in
  fabric/fabric-26.1|fabric/fabric-26.3|fabric/fabric-1.21.11)
    target="$root/$selected"
    mode=fabric ;;
  paper/paper-26.3)
    target="$root/$selected"
    mode=paper ;;
  *) echo "Usage: bash run-dynamic-faults.sh [fabric/fabric-26.1|fabric/fabric-26.3|fabric/fabric-1.21.11|paper/paper-26.3]" >&2; exit 64 ;;
esac
test_dir="$root/tests/e2e"
run="$target/run"
if [[ -e "$run" && ( ! -d "$run" || -n "$(find "$run" -mindepth 1 -maxdepth 1 -print -quit)" ) ]]; then
  echo "Refusing to overwrite existing run directory: $run" >&2
  exit 64
fi
export QQ_WS_PORT=8080 QQ_RCON_PORT=25575 QQ_JDWP_PORT=5007
export QQ_RCON_PASSWORD=queqiao-e2e QQ_FAULT_MODE="$mode"
ports=(25565 "$QQ_WS_PORT" "$QQ_RCON_PORT")
if [[ "$mode" == fabric ]]; then
  export QQ_ALLOW_THREAD_SUSPEND=1
  ports+=("$QQ_JDWP_PORT")
else
  unset QQ_ALLOW_THREAD_SUSPEND
fi
for port in "${ports[@]}"; do
  if (echo >"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "Port already in use: $port" >&2
    exit 65
  fi
done
if [[ "$mode" == fabric ]]; then
  cfg="$run/config/QueQiao"
  init=(-I "$test_dir/fault-jdwp.init.gradle" -PqqFaultJdwpPort="$QQ_JDWP_PORT")
else
  cfg="$run/plugins/QueQiao"
  # run-paper selects shadowJar automatically when present.
  init=()
fi
mkdir -p "$cfg"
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
printf 'command:\n  enable: true\n' > "$cfg/config.yml"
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
export QQ_FAULT_SERVER_LOG="$log" QQ_FAULT_COMMAND_STORE="$cfg/custom-commands.json"
(cd "$target"; exec setsid bash gradlew --no-daemon --no-configuration-cache --console=plain \
  "${init[@]}" runServer) >"$log" 2>&1 &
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
if node "$test_dir/dynamic-faults.js"; then
  exit 0
fi
if [[ "$mode" == fabric ]]; then
  mapfile -t server_jvms < <(jcmd -l | awk '/devlaunchinjector[.]Main|KnotServer/ {print $1}')
  if [[ "${#server_jvms[@]}" == 1 ]]; then
    timeout 15s jcmd "${server_jvms[0]}" Thread.print -l > "$run/fault-thread-dump.log" 2>&1 || true
  else
    echo "No unique test server JVM for thread dump" > "$run/fault-thread-dump.log"
  fi
fi
exit 1
