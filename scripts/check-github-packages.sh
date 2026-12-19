#!/usr/bin/env bash
# Check the profile Maven actually uses before any package write.
set -euo pipefail
cd "$(dirname "$0")/.."
pom="$(mktemp)"
trap 'rm -f "$pom"' EXIT
mvn -B -ntp -N -Pgithub_auth org.apache.maven.plugins:maven-help-plugin:3.6.0:effective-pom -Doutput="$pom"
python3 - "$pom" "${GITHUB_REPOSITORY:-lunasaw/Sip-Proxy}" "${1:-}" <<'PY'
import sys
from xml.etree import ElementTree

project = ElementTree.parse(sys.argv[1]).getroot()
if sys.argv[3] and project.findtext("{*}version") != sys.argv[3]:
    raise SystemExit(f"Expected Maven Central version {sys.argv[3]}")
expected = "https://maven.pkg.github.com/" + sys.argv[2]
for target in ("repository", "snapshotRepository"):
    path = f"{{*}}distributionManagement/{{*}}{target}/{{*}}"
    if project.findtext(path + "id") != "github_auth" or project.findtext(path + "url") != expected:
        raise SystemExit(f"Expected github_auth at {expected} for {target}")
    print(f"{target} -> {expected}")
PY
