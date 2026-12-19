#!/usr/bin/env bash
#
# apply-release-version.sh <version>
#
# 把指定版本号写回整个 reactor:
#   - 根 version、各模块 parent/自身 version(processAllModules);
#   - 两个版本属性 sip-proxy-common.version / gb28181-proxy.version。
#
# resolve-release-version.sh 在发布前调用。后续任务检出已写回版本的同一提交。

set -euo pipefail

target="${1:?usage: apply-release-version.sh <version>}"

mvn -q versions:set -DnewVersion="$target" -DprocessAllModules=true -DgenerateBackupPoms=false
mvn -q versions:set-property -Dproperty=sip-proxy-common.version -DnewVersion="$target" -DgenerateBackupPoms=false
mvn -q versions:set-property -Dproperty=gb28181-proxy.version  -DnewVersion="$target" -DgenerateBackupPoms=false
