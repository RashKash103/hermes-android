#!/usr/bin/env bash
# Runs the pinned Hermes and the bridge like the pod does, in locked-down containers, for local
# end-to-end testing with a real model.
#
#   scripts/real-hermes.sh up      start both (needs the key file below)
#   scripts/real-hermes.sh down    stop and remove both
#   scripts/real-hermes.sh logs    follow Hermes' log (logs bridge: the bridge's)
#
# The model key lives only in KEY_FILE, read by Docker with --env-file into the Hermes container;
# this script never reads or prints it, and the bridge never sees it. As in the pod, the bridge
# shares Hermes' network namespace and reaches the gateway on its loopback; the only port published
# is the bridge's, on the host's 127.0.0.1 (the emulator reaches it as 10.0.2.2). The gateway itself
# is never published.
#
# The bridge reads HERMES_BRIDGE_* settings from $STATE/bridge.env if it exists (paths in it are
# inside the container: the state directory is /state). Build its image first:
#
#   docker build -t hermes-android-bridge:dev bridge
#
# Local only. CI never runs this with a key.
set -euo pipefail

IMAGE=${HERMES_SANDBOX_IMAGE:-nousresearch/hermes-agent:v1.1.1@sha256:ddd4943cdf27b97202d3d045490bc4413cddfffd7d91ba7b04f06964b977ec6f}
BRIDGE_IMAGE=${HERMES_SANDBOX_BRIDGE_IMAGE:-hermes-android-bridge:dev}
NAME=${HERMES_SANDBOX_NAME:-hermes-sandbox}
KEY_FILE=${HERMES_SANDBOX_KEY_FILE:-$HOME/.config/hermes-sandbox/deepseek.env}
ROOT=${HERMES_SANDBOX_DIR:-$HOME/.local/state/hermes-sandbox}
DATA=$ROOT/hermes
STATE=$ROOT/bridge
PORT=${HERMES_SANDBOX_PORT:-18080}
MODEL=${HERMES_SANDBOX_MODEL:-deepseek-v4-flash}
PROVIDER=${HERMES_SANDBOX_PROVIDER:-deepseek}
# Seconds an approval waits before Hermes refuses it; Hermes' own default (300) when unset. A short
# one lets a test see a card expire.
APPROVAL_TIMEOUT=${HERMES_SANDBOX_APPROVAL_TIMEOUT:-}

LOCKDOWN=(--init --user "$(id -u):$(id -g)" --read-only --cap-drop ALL --security-opt no-new-privileges)

up() {
  [[ -f "$KEY_FILE" ]] || { echo "No key file at $KEY_FILE (one line: DEEPSEEK_API_KEY=...)" >&2; exit 1; }
  if [[ "$(stat -c %a "$KEY_FILE")" != 600 ]]; then
    echo "$KEY_FILE should be mode 600: chmod 600 '$KEY_FILE'" >&2
    exit 1
  fi
  mkdir -p "$DATA/home" "$DATA/workspace" "$STATE"
  chmod 700 "$ROOT" "$DATA" "$STATE"
  # Written each start so the sandbox can't drift; approvals stay manual so every risky command
  # comes to the phone.
  cat > "$DATA/config.yaml" <<EOF
model:
  default: $MODEL
  provider: $PROVIDER
approvals:
  mode: manual
${APPROVAL_TIMEOUT:+  timeout: $APPROVAL_TIMEOUT
}plugins:
  enabled:
    - hermes-android
EOF
  chmod 600 "$DATA/config.yaml"
  # The bridge's plugin, installed as the pod's init container installs it.
  docker run --rm "${LOCKDOWN[@]}" --network none -v "$DATA:/opt/data" "$BRIDGE_IMAGE" \
    install-plugin /opt/data/plugins >/dev/null
  down >/dev/null 2>&1 || true
  rm -f "$DATA/gateway.sock"  # a stale one from the last run would look ready
  docker run -d --name "$NAME" "${LOCKDOWN[@]}" \
    --tmpfs /tmp:rw,size=256m --memory 2g --pids-limit 512 \
    -p "127.0.0.1:$PORT:8080" \
    --env-file "$KEY_FILE" \
    -e HERMES_HOME=/opt/data -e HOME=/opt/data/home -e TMPDIR=/tmp \
    -e PYTHONDONTWRITEBYTECODE=1 \
    -e GATEWAY_ALLOW_ALL_USERS=false -e EMAIL_ALLOW_ALL_USERS=false -e API_SERVER_ENABLED=false \
    -v "$DATA:/opt/data" \
    --entrypoint /opt/hermes/bin/hermes \
    "$IMAGE" gateway run >/dev/null
  printf 'Waiting for Hermes'
  for _ in $(seq 60); do
    [[ -S "$DATA/gateway.sock" ]] && break
    printf .; sleep 1
  done
  [[ -S "$DATA/gateway.sock" ]] || { echo; echo "No gateway socket after 60s; see: $0 logs" >&2; exit 1; }
  echo " ready."
  local env_file=()
  [[ -f "$STATE/bridge.env" ]] && env_file=(--env-file "$STATE/bridge.env")
  docker run -d --name "$NAME-bridge" "${LOCKDOWN[@]}" \
    --network "container:$NAME" --memory 256m --pids-limit 128 \
    "${env_file[@]}" \
    -e HERMES_HOME=/opt/data -e HERMES_BRIDGE_DB=/state/bridge.db -e HERMES_BRIDGE_LISTEN=0.0.0.0:8080 -e HERMES_BRIDGE_AUTH=none \
    -v "$DATA:/opt/data" -v "$STATE:/state" \
    "$BRIDGE_IMAGE" serve >/dev/null
  echo "Bridge on http://127.0.0.1:$PORT (emulator: http://10.0.2.2:$PORT)"
}

down() {
  # A clean stop lets Hermes end its sessions; a kill leaves them unended.
  docker stop -t 30 "$NAME-bridge" "$NAME" >/dev/null 2>&1 || true
  docker rm -f "$NAME-bridge" "$NAME" >/dev/null
  echo stopped
}

case "${1:-}" in
  up) up ;;
  down) down ;;
  logs) if [[ "${2:-}" == bridge ]]; then docker logs -f "$NAME-bridge"; else docker logs -f "$NAME"; fi ;;
  *) sed -n '2,21p' "$0"; exit 2 ;;
esac
