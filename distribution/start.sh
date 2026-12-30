#!/bin/sh
set -eu
cd "$(dirname "$0")"
bin=java
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then bin="$JAVA_HOME/bin/java"; fi
if [ -n "${FRONTIER_JAVA:-}" ]; then bin="$FRONTIER_JAVA"; fi
exec "$bin" -Xms32m -Xmx256m -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar frontier-setup.jar "$@"

