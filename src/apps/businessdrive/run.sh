#!/usr/bin/env bash
# BusinessDrive. No model, no key and no network unless you leave out --offline.
#   ./run.sh --offline                 (http://127.0.0.1:8790: stand-in models, fake channels, the demo workspace)
#   ./run.sh                           (live: needs workspaces/, the encrypted secret store and prices.properties; see the README)
#   ./run.sh token                     (a new API token and the SHA-256 to put in a workspace file)
# It needs the llm4j jars in ~/.m2: run `make setup` at the root of the checkout once.
set -euo pipefail
cd "$(dirname "$0")"
mvn -q -DskipTests compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
CP="target/classes:$(cat target/classpath.txt)"
if [ "${1:-}" = "token" ]; then exec java -cp "$CP" io.github.llm4j.businessdrive.Main token; fi
exec java -Dorg.slf4j.simpleLogger.defaultLogLevel=warn -Djava.util.logging.config.file=logging.properties \
  -cp "$CP" io.github.llm4j.businessdrive.Main serve "$@"
