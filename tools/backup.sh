#!/usr/bin/env bash
# debug版のみ。使い方: backup.sh save | restore
set -e
F=auralis-state.xml
if [ "$1" = save ]; then
  adb exec-out run-as io.github.mahirugame.auralis cat shared_prefs/state.xml > $F
  grep -q '</map>' $F && echo "保存: $F" || { echo "失敗。アンインストールしないこと"; exit 1; }
elif [ "$1" = restore ]; then
  grep -q '</map>' $F
  adb shell am force-stop io.github.mahirugame.auralis
  adb exec-in run-as io.github.mahirugame.auralis sh -c 'mkdir -p shared_prefs && cat > shared_prefs/state.xml' < $F
  echo 復元しました
else echo "save か restore を指定"; exit 1; fi
