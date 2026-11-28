#!/usr/bin/env bash
# Runs today's Injection Weather once: reads the feeds and papers, probes the models, writes out/<date>/.
# Needs XAI_API_KEY in the environment (weave keys weather.loom --probe says whether xAI accepts it).
set -euo pipefail
cd "$(dirname "$0")"
WEAVE_JAR=$(ls ../../loom/ai-agent4j-loom/target/ai-agent4j-loom-*-cli.jar 2>/dev/null | head -1 || true)
if [ -z "$WEAVE_JAR" ]; then
  echo "Build the weave CLI first: (cd ../../.. && make setup)" >&2
  exit 2
fi
# weave uses target/classes and the jars target/classpath.txt lists (the documents module for the papers)
mvn -q -DskipTests package dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
exec java -Djava.util.logging.config.file=logging.properties -jar "$WEAVE_JAR" \
  run weather.loom --journal "runs/$(date -u +%F)-$(date -u +%H%M%S)" "$@"
