#!/usr/bin/env bash
# 使い方: check_apk.sh 新しいapk [端末から取り出した今のapk]
tool() { command -v "$1" || ls "$ANDROID_HOME"/build-tools/*/"$1" 2>/dev/null | sort -V | tail -1; }
AAPT=$(tool aapt2); SIGNER=$(tool apksigner)
cert() { "$SIGNER" verify --min-sdk-version 28 --print-certs "$1" | grep -m1 'SHA-256' | awk '{print $NF}'; }
echo "== 署名 SHA-256"; new=$(cert "$1"); echo "new: $new"
if [ -n "$2" ]; then old=$(cert "$2"); echo "old: $old"
  [ -n "$new" ] && [ "$new" = "$old" ] && echo "署名一致: 上書き可(versionCodeが下がらない場合)" || echo "署名不一致か取得失敗: 上書き不可の可能性。先にバックアップ"
fi
echo "== 署名 SHA-1 (Google Cloudのキー制限に登録)"; "$SIGNER" verify --min-sdk-version 28 --print-certs "$1" | grep -m1 'SHA-1' | awk '{print toupper($NF)}' | sed 's/../&:/g; s/:$//'
echo "== Manifest"; "$AAPT" dump xmltree "$1" --file AndroidManifest.xml | grep -E 'versionCode|versionName'
"$AAPT" dump xmltree "$1" --file AndroidManifest.xml | grep -A14 'E: receiver'
echo "== res/xml/admin.xml"; "$AAPT" dump xmltree "$1" --file res/xml/admin.xml
if unzip -p "$1" 'classes*.dex' | grep -aq 'Lapp/auralis/Admin;'; then echo "dex: Adminクラスの参照あり"; else echo "NG: dexにAdminがない"; exit 1; fi
