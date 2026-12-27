#!/usr/bin/env bash
# Job Scout: a daily job-application workflow on llm4j. No model, no key, no network and no mail unless you ask.
#   ./run.sh              the whole story in under a minute (weeks of daily runs, a stand-in answering for you)
#   ./run.sh today        one day where you answer every question yourself
#   ./run.sh help         everything else
# It needs the llm4j jars in ~/.m2: run `make setup` at the root of the checkout once.
set -euo pipefail
cd "$(dirname "$0")"
mvn -q -DskipTests compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
exec java -Dorg.slf4j.simpleLogger.defaultLogLevel=warn -Djava.util.logging.config.file=logging.properties \
  -cp "target/classes:$(cat target/classpath.txt)" io.github.llm4j.examples.jobscout.JobScout "$@"
