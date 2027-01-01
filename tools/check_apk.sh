#!/usr/bin/env bash
# 使い方: check_apk.sh 新しいapk [端末から取り出した今のapk] [期待ABI(任意: arm64-v8a|armeabi-v7a|x86|x86_64|universal)]
set -euo pipefail
tool() { command -v "$1" || ls "$ANDROID_HOME"/build-tools/*/"$1" 2>/dev/null | sort -V | tail -1; }
AAPT=$(tool aapt2); SIGNER=$(tool apksigner)
cert() { "$SIGNER" verify --min-sdk-version 28 --print-certs "$1" | grep -m1 'SHA-256' | awk '{print $NF}'; }
echo "== 署名 SHA-256"; new=$( (set +o pipefail; cert "$1") 2>/dev/null || true ); echo "new: ${new:-未署名または検証失敗}"
if [ -n "${2:-}" ]; then old=$( (set +o pipefail; cert "$2") 2>/dev/null || true ); echo "old: ${old:-未署名または検証失敗}"
  [ -n "$new" ] && [ "$new" = "$old" ] && echo "署名一致: 上書き可(versionCodeが下がらない場合)" || echo "署名不一致か取得失敗: 上書き不可の可能性。先にバックアップ"
fi
echo "== 署名 SHA-1 (Google Cloudのキー制限に登録)"; (set +o pipefail; "$SIGNER" verify --min-sdk-version 28 --print-certs "$1" 2>/dev/null | grep -m1 'SHA-1' | awk '{print toupper($NF)}' | sed 's/../&:/g; s/:$//') || true
echo "== Manifest"; "$AAPT" dump xmltree "$1" --file AndroidManifest.xml | grep -E 'versionCode|versionName'
"$AAPT" dump xmltree "$1" --file AndroidManifest.xml | grep -A14 'E: receiver'
ADMIN_XML=$( (set +o pipefail; "$AAPT" dump resources "$1" | awk '/ xml\/admin$/{getline; for(i=1;i<=NF;i++) if($i ~ /^res\/.*\.xml$/){print $i; exit}}') )
if [ -z "$ADMIN_XML" ]; then echo "NG: xml/admin リソースが見つからない"; exit 1; fi
echo "== xml/admin ($ADMIN_XML)"; "$AAPT" dump xmltree "$1" --file "$ADMIN_XML"
dex_has() { unzip -p "$1" 'classes*.dex' | LC_ALL=C grep -aF "$2" >/dev/null; }
if dex_has "$1" 'Lapp/auralis/Admin;'; then echo "dex: Adminクラスの参照あり"; else echo "NG: dexにAdminがない"; exit 1; fi
# R8有効化後の回帰防止チェック（Manifest登録クラス・Shizukuリフレクション・libavdevice）
for cls in 'Lapp/auralis/ResumeReceiver;' 'Lapp/auralis/InstallReceiver;' 'Lapp/auralis/NotificationDismissReceiver;' 'Lapp/auralis/PlaybackService;' 'Lapp/auralis/UpdateService;' 'Lrikka/shizuku/Shizuku;' 'Lrikka/shizuku/ShizukuProvider;'; do
  if dex_has "$1" "$cls"; then echo "dex: OK $cls"; else echo "NG: dexに $cls がない（proguard-rules.pro を確認）"; exit 1; fi
done
if dex_has "$1" 'newProcess'; then echo "dex: OK newProcess (Shizukuリフレクション文字列)"; else echo "NG: newProcess が見つからない"; exit 1; fi
echo "== ABI / libavdevice 確認"
ABIS=$(unzip -Z1 "$1" 'lib/*/*.so' | cut -d/ -f2 | sort -u | tr '\n' ' ')
echo "収録ABI: ${ABIS:-なし}"
if [ -n "${3:-}" ] && [ "$3" != "universal" ]; then
  if [ "$(echo "$ABIS" | wc -w)" -ne 1 ] || [ "$(echo "$ABIS" | xargs)" != "$3" ]; then
    echo "NG: 期待ABI=$3 に対して実際=$ABIS"; exit 1
  fi
fi
for abi in $ABIS; do
  target="lib/$abi/libavdevice.so"; [ "$abi" = "armeabi-v7a" ] && target="lib/$abi/libavdevice_neon.so"
  sz=$(unzip -l "$1" "$target" 2>/dev/null | awk 'NR==4{print $1}')
  if [ -n "$sz" ] && [ "$sz" -gt 0 ]; then echo "native: OK $target (${sz}B)"; else echo "NG: $target が欠落または空"; exit 1; fi
done
echo "== ライセンス文書 (res/*.txt) 確認"
TXT_CNT=$( (set +o pipefail; unzip -Z1 "$1" 'res/*.txt' 2>/dev/null | wc -l) )
echo "res/*.txt 件数: $TXT_CNT"
if [ "$TXT_CNT" -ge 3 ]; then echo "license: OK ($TXT_CNT >= 3)"; else echo "NG: res/*.txt が不足 ($TXT_CNT < 3)。res/raw/keep.xml を確認"; exit 1; fi
echo "== libavdevice LIBAVDEVICE_60 シンボル / PLATFORM_hid_ / 16KB LOAD アライメント確認"
READELF=$(command -v readelf || command -v llvm-readelf || find "${ANDROID_HOME:-/nonexistent}/ndk" -name llvm-readelf 2>/dev/null | sort -V | tail -1 || true)
if [ -z "$READELF" ]; then
  echo "WARN: readelf/llvm-readelf が見つからないため ELF 検査をスキップ"
else
  TMP_SO=$(mktemp -d)
  trap 'rm -rf "$TMP_SO"' EXIT
  unzip -q -o "$1" 'lib/*/*.so' -d "$TMP_SO"
  REQUIRED_SYMS="av_device_ffversion av_input_audio_device_next av_input_video_device_next av_output_audio_device_next av_output_video_device_next avdevice_app_to_dev_control_message avdevice_configuration avdevice_dev_to_app_control_message avdevice_free_list_devices avdevice_license avdevice_list_devices avdevice_list_input_sources avdevice_list_output_sinks avdevice_register_all avdevice_version"
  for abi in $ABIS; do
    avd="$TMP_SO/lib/$abi/libavdevice.so"; [ "$abi" = "armeabi-v7a" ] && avd="$TMP_SO/lib/$abi/libavdevice_neon.so"
    DYNSYMS=$("$READELF" --dyn-syms -W "$avd")
    hid_cnt=$(echo "$DYNSYMS" | grep -c 'PLATFORM_hid_' || true)
    if [ "$hid_cnt" -ne 0 ]; then
      echo "NG: $abi $(basename "$avd") に未解決の PLATFORM_hid_ シンボルあり (count=$hid_cnt)"; exit 1
    fi
    echo "hid: OK $abi $(basename "$avd") (PLATFORM_hid_: 0)"
    missing=""
    for sym in $REQUIRED_SYMS; do
      if ! echo "$DYNSYMS" | grep -qE "[[:space:]]${sym}(@@LIBAVDEVICE_60)?([[:space:]]|$)"; then
        missing="$missing $sym"
      fi
    done
    sym_cnt=$(echo "$DYNSYMS" | awk '$7 != "UND" && /LIBAVDEVICE_60/' | wc -l)
    if [ -n "$missing" ] || [ "$sym_cnt" -lt 15 ]; then
      echo "NG: $abi $(basename "$avd") の LIBAVDEVICE_60 シンボル不足 (count=$sym_cnt, missing:$missing)"; exit 1
    fi
    echo "sym: OK $abi $(basename "$avd") (LIBAVDEVICE_60: ${sym_cnt} symbols)"
    for so in "$TMP_SO/lib/$abi"/*.so; do
      bn=$(basename "$so")
      bad_align=$("$READELF" -l -W "$so" | awk '/^[[:space:]]*LOAD[[:space:]]/{print $NF}' | while read -r al; do [ -n "$al" ] && [ $((al)) -lt 16384 ] && echo "$al"; done | sort -u | tr '\n' ' ' | sed 's/ *$//' || true)
      if [ -n "$bad_align" ]; then
        echo "NG: $abi/$bn が 16KB 未満の LOAD アライメント (align=$bad_align)"; exit 1
      fi
    done
    echo "align: OK $abi (全.soが16KB以上)"
  done
fi
