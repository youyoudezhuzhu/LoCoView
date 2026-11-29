#!/usr/bin/env bash
# 串行化 Gradle 构建（本机内存 7.7GB，并行构建会 OOM）
set -euo pipefail
cd "$(dirname "$0")/.."
exec 9>/tmp/locoview-build.lock
flock 9
export ANDROID_HOME=/opt/android-sdk
exec ./gradlew "$@"
