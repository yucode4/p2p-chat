#!/usr/bin/env bash
# Starts this node (and its private database) on the first free port, beginning at 8080.
#
#   ./start.sh                      first free port from 8080 upwards
#   NODE_PORT=9000 ./start.sh       first free port from 9000 upwards
#
# Nodes started this way on one machine discover each other automatically.
#
# If the node is already running, its current port is kept. Other settings (P2P_NODE_NAME,
# P2P_SEEDS, P2P_ADVERTISE_URL, DB_PASSWORD, COMPOSE_PROJECT_NAME) are passed through.
set -euo pipefail
cd "$(dirname "$0")"

if docker compose version >/dev/null 2>&1; then
  compose=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  compose=(docker-compose)
else
  echo "Docker Compose is not installed." >&2
  exit 1
fi

port_in_use() {
  (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null
}

first_port=${NODE_PORT:-8080}

# Keep the port of a node that is already running, so a second run never moves it.
running=$("${compose[@]}" port node 8080 2>/dev/null | sed -n 's/.*:\([0-9][0-9]*\)$/\1/p' | head -n 1 || true)

if [ -n "$running" ]; then
  port=$running
  echo "Node is already running on port $port; keeping that port."
else
  port=${NODE_PORT:-8080}
  last=$((port + 100))
  while port_in_use "$port"; do
    echo "Port $port is in use, trying $((port + 1))."
    port=$((port + 1))
    if [ "$port" -gt "$last" ] || [ "$port" -gt 65535 ]; then
      echo "No free port found between ${NODE_PORT:-8080} and $last." >&2
      exit 1
    fi
  done
fi

export NODE_PORT=$port

# Nodes on this machine find each other automatically: unless seeds were given, look for
# other nodes on the ten ports from where the search started (this node's own port is ignored).
if [ -z "${P2P_SEEDS:-}" ]; then
  base=${first_port}
  seeds=""
  for candidate in $(seq "$base" $((base + 9))); do
    seeds="${seeds:+$seeds,}http://host.docker.internal:$candidate"
  done
  export P2P_SEEDS=$seeds
fi
if [ "${compose[0]}" = "docker-compose" ]; then
  # Legacy Compose 1.x cannot recreate containers on current Docker Engine versions.
  "${compose[@]}" down >/dev/null 2>&1 || true
fi
"${compose[@]}" up --build -d

echo
echo "Node started: http://localhost:$port"
echo "Logs: ${compose[*]} logs -f node     Stop: ${compose[*]} down"
