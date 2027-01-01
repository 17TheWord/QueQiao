#!/usr/bin/env bash
# QueQiao 端到端验证编排脚本
#
# 用法：
#   ./run.sh <目标目录>            例：./run.sh fabric/fabric-1.21.11
#   ./run.sh <目标目录> --skip-server   服务端已在运行时，只跑测试
#   ./run.sh <目标目录> --mc-port 25566 --ws-port 8081
#
# 做完三件事：准备运行配置 → 起服并等就绪 → 跑 e2e.js → 清理。

set -uo pipefail

TARGET="${1:-}"
shift || true

SKIP_SERVER=0
LEGACY_COMPLETION=0
MC_PORT=25565
WS_PORT=8080
while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-server) SKIP_SERVER=1; shift ;;
    --legacy-completion) LEGACY_COMPLETION=1; shift ;;
    --mc-port) MC_PORT="$2"; shift 2 ;;
    --ws-port) WS_PORT="$2"; shift 2 ;;
    *) echo "未知参数: $1"; exit 64 ;;
  esac
done

if [[ -z "$TARGET" || ! -d "$TARGET" ]]; then
  echo "用法: ./run.sh <目标目录> [--skip-server] [--mc-port N] [--ws-port N]"
  echo "可用目录示例:"
  ls -d ../fabric/*-* ../forge/*-* 2>/dev/null | grep -v origin | head -5
  exit 64
fi

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TARGET_ABS="$(cd "$TARGET" && pwd)"
LOADER_NAME="$(basename "$(dirname "$TARGET_ABS")")"
if [[ "$LOADER_NAME" == "neoforge" ]]; then
  RUN_DIR="$TARGET_ABS/runs/server"
else
  RUN_DIR="$TARGET_ABS/run"
fi
LOG="$RUN_DIR/server-e2e.log"
if [[ "$LEGACY_COMPLETION" -eq 1 ]]; then
  if [[ "$SKIP_SERVER" -eq 1 || ! "$LOADER_NAME" =~ ^(gtnh|cleanroom)$ ]]; then
    echo "旧版补全探针只允许 GTNH/Cleanroom 的独立测试服" >&2
    exit 64
  fi
  # ForgeGradle and Cleanroom may pre-create development artifacts in run/.
  # Refuse any pre-existing mutable server or world data, even on CI.
  for existing in "$RUN_DIR/server.properties" "$RUN_DIR/config/QueQiao" "$RUN_DIR/world" "$RUN_DIR/ops.txt" "$RUN_DIR/ops.json"; do
    if [[ -e "$existing" || -L "$existing" ]]; then
      echo "拒绝覆盖旧服测试数据: $existing" >&2
      exit 64
    fi
  done
  if [[ -L "$RUN_DIR" || -L "$RUN_DIR/config" ]]; then
    echo "拒绝使用符号链接测试目录" >&2
    exit 64
  fi
fi

# 从目录名推导 MC 版本： fabric-1.21.11 → 1.21.11
BASE="$(basename "$TARGET_ABS")"
MC_VERSION="${BASE##*-}"
[[ "$MC_VERSION" =~ ^[0-9] ]] || MC_VERSION="1.21.11"

SERVER_PID=""

cleanup() {
  local code=$?
  if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
    echo "→ 停止服务端 (PID $SERVER_PID)"
    kill "$SERVER_PID" 2>/dev/null
    sleep 3
    kill -9 "$SERVER_PID" 2>/dev/null
  fi
  if [[ "$LEGACY_COMPLETION" -eq 1 ]]; then
    if [[ -n "$SERVER_PID" ]]; then
      kill -TERM -- "-$SERVER_PID" 2>/dev/null || true
      sleep 3
      kill -KILL -- "-$SERVER_PID" 2>/dev/null || true
    fi
    exit "$code"
  fi
  # 兜底：gradlew 会 fork 出真正的 MC 进程，父进程被杀后子进程可能残留
  case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*)
      powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"name='java.exe'\" | Where-Object { \$_.CommandLine -like '*devlaunchinjector*' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force -ErrorAction SilentlyContinue }" 2>/dev/null
      ;;
    *)
      pkill -f devlaunchinjector 2>/dev/null
      ;;
  esac
  exit $code
}
trap cleanup EXIT INT TERM

prepare_run_dir() {
  mkdir -p "$RUN_DIR"
  [[ -f "$RUN_DIR/eula.txt" ]] || printf 'eula=true\n' > "$RUN_DIR/eula.txt"

  if [[ ! -f "$RUN_DIR/server.properties" ]]; then
    cat > "$RUN_DIR/server.properties" <<EOF
online-mode=false
server-ip=127.0.0.1
server-port=$MC_PORT
motd=QueQiao E2E
max-players=5
level-type=minecraft\:flat
generate-structures=false
spawn-monsters=false
spawn-npcs=false
spawn-animals=false
view-distance=4
simulation-distance=4
enable-rcon=true
rcon.port=$((MC_PORT + 10))
rcon.password=queqiao-e2e
EOF
    echo "→ 已生成 server.properties（离线模式 / 超平坦 / 开 RCON）"
  else
    echo "→ 复用已有 server.properties"
    if ! grep -q '^online-mode=false' "$RUN_DIR/server.properties"; then
      echo "  ! 警告：online-mode 不是 false，假玩家将无法登录"
      echo "  ! 请在 $RUN_DIR/server.properties 中设置 online-mode=false"
    fi
  fi
}

port_listening() {
  local p="$1"
  if command -v ss >/dev/null 2>&1; then
    ss -ltn 2>/dev/null | grep -q ":$p "
  elif command -v netstat >/dev/null 2>&1; then
    # Windows 的 netstat 不支持 -ltn，只能 -ano 匹配 LISTENING；Linux 用 -ltn
    netstat -ano 2>/dev/null | grep -q ":$p .*LISTENING" \
      || netstat -ltn 2>/dev/null | grep -q ":$p "
  else
    return 1
  fi
}

check_ports() {
  for p in "$MC_PORT" "$WS_PORT"; do
    if port_listening "$p"; then
      echo "✗ 端口 $p 已被占用，请先释放或改用 --mc-port / --ws-port"
      exit 65
    fi
  done
}

if [[ "$SKIP_SERVER" -eq 0 ]]; then
  check_ports
  prepare_run_dir
  if [[ "$LEGACY_COMPLETION" -eq 1 ]]; then
    mkdir -p "$RUN_DIR/config/QueQiao"
    printf 'command:\n  enable: true\n' > "$RUN_DIR/config/QueQiao/config.yml"
  fi

  echo "→ 启动服务端：$TARGET_ABS（MC $MC_VERSION）"
  # 仓库里的 gradlew 没有 exec bit（git 记录为 100644），
  # Linux 上直接 ./gradlew 会 Permission denied；Windows 因不认 exec bit 所以本地测不出来
  chmod +x "$TARGET_ABS/gradlew" 2>/dev/null || true
  if [[ "$LEGACY_COMPLETION" -eq 1 ]]; then
    ( cd "$TARGET_ABS" && exec setsid bash gradlew --no-daemon --console=plain runServer ) > "$LOG" 2>&1 &
  else
    ( cd "$TARGET_ABS" && ./gradlew runServer --console=plain ) > "$LOG" 2>&1 &
  fi
  SERVER_PID=$!

  echo "→ 等待 WebSocket Server 就绪（端口 $WS_PORT，最多 600 秒）…"
  READY=0
  for _ in $(seq 1 300); do
    # 探端口比 grep 日志可靠：gradlew 输出重定向到文件时会被块缓冲，日志可能迟迟不落盘
    if port_listening "$WS_PORT"; then
      if [[ "$LEGACY_COMPLETION" -eq 0 ]] || grep -q 'Done (' "$LOG"; then READY=1; break; fi
    fi
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then break; fi
    sleep 2
  done

  if [[ "$READY" -ne 1 ]]; then
    echo "✗ 服务端未就绪，日志末尾："
    tail -30 "$LOG" 2>/dev/null
    exit 66
  fi
  echo "→ 服务端就绪"
  grep -E "Done \(|WebSocket Server 在" "$LOG" 2>/dev/null | tail -2 | sed 's/^/  /'
fi

cd "$ROOT/tests/e2e" || exit 67
[[ -d node_modules ]] || npm i --no-audit --no-fund > /dev/null 2>&1

if [[ "${QQ_CAPABILITIES:-0}" == 1 && "$SKIP_SERVER" == 0 ]]; then
  node capabilities.js "$LOADER_NAME" "$WS_PORT" || exit 1
fi

echo "→ 执行 e2e 验证"
if [[ "$LEGACY_COMPLETION" -eq 1 ]]; then
  node legacy-completion.js "$MC_VERSION" "$MC_PORT" "$WS_PORT"
  exit $?
fi
node e2e.js --loader "$LOADER_NAME" --ws-port "$WS_PORT" --mc-port "$MC_PORT" --version "$MC_VERSION"
TEST_CODE=$?
exit $TEST_CODE
