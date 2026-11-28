#!/usr/bin/env bash
# Runs today's Injection Weather once: reads the feeds and papers, probes the models, writes out/<date>/.
# Needs XAI_API_KEY in the environment. Run it from this folder (FRAMEWORK_GAPS.md, G10).
set -euo pipefail
cd "$(dirname "$0")"
WEAVE_JAR=$(ls ../../loom/ai-agent4j-loom/target/ai-agent4j-loom-*-cli.jar 2>/dev/null | head -1 || true)
if [ -z "$WEAVE_JAR" ]; then
  echo "Build the weave CLI first: (cd ../../.. && make setup)" >&2
  exit 2
fi
mvn -q -DskipTests package dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
# weave carries llm4j itself; the tasks need PDFBox besides.
PDF=$(tr ':' '\n' < target/classpath.txt | grep -E 'pdfbox|fontbox|commons-logging' | tr '\n' ':')
exec java -Dorg.slf4j.simpleLogger.defaultLogLevel=warn -Djava.util.logging.config.file=logging.properties \
  -cp "$WEAVE_JAR:target/classes:$PDF" io.github.llm4j.loom.cli.WeaveCLI \
  run weather.loom -w Weather --journal "runs/$(date -u +%F)-$(date -u +%H%M%S)" "$@"
