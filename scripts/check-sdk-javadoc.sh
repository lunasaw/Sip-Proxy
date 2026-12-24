#!/usr/bin/env bash
# Generate and verify the SDK documentation locally without publishing it.
set -euo pipefail
cd "$(dirname "$0")/.."

mvn -B -ntp -Pgithub_auth -DskipTests -pl '!sip-test,!sip-test/gb28181-test' \
  -Dmaven.compiler.release=17 -Ddoclint=none -Dnotimestamp=true \
  -DdetectJavaApiLink=false -DdetectOfflineLinks=false \
  -Dencoding=UTF-8 -Ddocencoding=UTF-8 -Dcharset=UTF-8 \
  org.apache.maven.plugins:maven-javadoc-plugin:3.6.3:aggregate
cd target/site/apidocs
test -s index.html
for pkg in sip.common gb28181.common gbproxy.client gbproxy.server sipgateway.core sipgateway.gb28181; do
  grep -Fq "io.github.lunasaw.$pkg." element-list
done
if grep -Fq 'io.github.lunasaw.gbproxy.test' element-list; then
  echo 'Test module included in public API documentation' >&2
  exit 1
fi
