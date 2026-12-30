#!/usr/bin/env bash
# 一括テスト: USB(PC上) → 単体テストとLintとビルド → 端末があれば実機テスト
set -e
cd "$(dirname "$0")/.."
bash app/src/test/cpp/run.sh
gradle testDebugUnitTest lintDebug assembleDebug
if command -v adb >/dev/null && adb devices | grep -qw device; then gradle connectedDebugAndroidTest; else echo "端末なし: 実機テストは省略"; fi
