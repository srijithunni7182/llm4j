#!/usr/bin/env bash
# Starts Tinker. Needs XAI_API_KEY in the environment and the core library installed
# (from the repository root: mvn -pl src/ai-agent4j -am -DskipTests install).
#   ./run.sh                      the face at http://127.0.0.1:8787/
#   ./run.sh chat                 talk in the terminal
#   ./run.sh say "Where is Izzy?" one spoken answer, saved as tinker-reply.mp3
#   ./run.sh radio                record the Orbit Report
set -euo pipefail
cd "$(dirname "$0")"
if [ -z "${XAI_API_KEY:-}" ]; then
  echo "Tinker needs XAI_API_KEY (an xAI key) in the environment." >&2
  exit 2
fi
args=""
for word in "$@"; do args+="\"${word//\"/\\\"}\" "; done
exec mvn -q compile exec:java -Dexec.args="${args:-serve}"
