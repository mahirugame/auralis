# 第三者ライブラリ

| ライブラリ | ライセンス | 備考 |
|---|---|---|
| AndroidX / Jetpack Compose / Media3 1.4.1(MIDI拡張含む) / Kotlin / Gradle Wrapper | Apache-2.0 | `licenses/Apache-2.0.txt` を同梱 |
| JSyn `com.github.philburk:jsyn:40a41092cbab558d7d410ec43d93bb1e4121e86a`（Media3 MIDI経由、JitPack） | Apache-2.0 | 上流（philburk/jsyn）の `build.gradle` の公開POMで「The Apache License, Version 2.0」と明記。Media3の `media3-exoplayer-midi` POMが依存を宣言。著作権表示の保持のみで、本体（Apache-2.0）と両立する |
| `io.github.jamaismagic.ffmpeg:ffmpeg-kit-main-full-16kb:6.1.4`（JamaisMagic版16KB対応ビルド、配布元 https://github.com/JamaisMagic/ffmpeg-kit-16KB ）＋依存 `com.arthenica:smart-exception-java:0.2.1` | **LGPL-3.0**。POMでLGPLv3を宣言し、AAR実物検証（2026-12-30）でも、埋め込みconfigure文字列に `--enable-gpl` が無く（`--enable-version3` のみ）、全ABIの主要libに「license: LGPL version 3 or later」を確認し、「GPL version 3 or later」は0件、同梱 `res/raw/license.txt` はLGPL-3.0全文であることを確認済み。smart-exception-javaはBSD-3-Clause（POMで確認） | 外部ライブラリ約42件（cpu_features、dav1d、expat、fontconfig、freetype、fribidi、giflib、gmp、gnutls、harfbuzz、kvazaar、lame、leptonica、libaom、libass、libiconv、libilbc、libogg、libpng、libsndfile、libtheora、libuuid、libvorbis、libvpx、libwebp、libxml2、nettle、opencore_amr、openh264、opus、shine、snappy、soxr、speex、srt、tesseract、twolame、vo_amrwbenc、zimg等）のライセンスファイルがAARに同梱される（各外部ライブラリ自体の文書であり、FFmpegKitバンドル全体のライセンスではない）。有効化libはfontconfig、freetype、fribidi、gmp、gnutls、mp3lame、ass、iconv、theora、vorbis、vpx、webp、xml2、opencore-amrnb、shine、speex、dav1d、kvazaar、ilbc、opus、soxr、aom、chromaprint、tesseract、openh264、vo-amrwbenc、zimg、zlib、mediacodec、snappy、libsrt等で、gplフラグは無い。libx265は含まれていない（`libx264` 文字列はlibffmpegkit.so内のコマンドライン処理文字列のみで、有効化リスト外）。AARのSHA-256は `9a0261ce4bfea1d91769fe4517f9137123db023a6b2c0a22f16e9f1e8ecbc07e`（Maven Central公開値と一致、76,740,749 bytes）。ソース入手先と差し替え方法は下記「FFmpegKit（LGPL）のソース入手と差し替え」を参照。なお32ビットABI（armeabi-v7a、x86）の `libc++_shared.so` のELFアライメントは0x1000であり、arm64-v8aとx86_64は0x4000以上を確認済み |
| libusb 1.0.27 | LGPL-2.1 | `licenses/libusb-LGPL-2.1.txt` を同梱。`CMakeLists.txt` の `FetchContent` が `https://github.com/libusb/libusb.git` のタグ `v1.0.27` を取得し、共有ライブラリ `libusb1.0.so` として同梱、`libauralisusb.so` から動的リンク。対応ソースは同タグから入手可能。差し替えは `.so` 置換＋再ビルドで可能（署名済みAPKのその場差し替え方法は未提供） |
| Shizuku API 13.1.5（`dev.rikka.shizuku:api` / `:provider`、および依存の `:aidl` / `:shared`） | **MIT License** | 配布元POM（api／provider両方）と上流 `RikkaApps/Shizuku-API` の `LICENSE`（Copyright (c) 2021 RikkaW）でMITと確認。全文を `licenses/Shizuku-API-MIT.txt` に同梱済み。「Apache-2.0」表記は別プロジェクト（Shizuku本体 `rikkaapps/shizuku`）のもので、APIライブラリとは異なる。MITの条件は著作権表示と許可表示の保持のみで、本体と両立する |
| Gradle Wrapper | Apache-2.0 | |

APKを配布する場合は、LGPLの全文同梱と、該当ライブラリのソース入手方法の案内・差し替え可能性の確保が必要です。本ソースはFFmpegKitをLGPLビルド（JamaisMagic版MAIN 6.1.4）で使用するため、本体Apache-2.0＋LGPL部品同梱の構成が、LGPL配布条件（通知・全文同梱・ソース入手案内・改変／再リンク条件）の整備を条件に成立し得ます。

本体（Auralis）のライセンス構成は、本体＝Apache-2.0（Copyright 2026 mahiru。改変版をオープンソースにする義務はなく、第3条の特許ライセンス条項を含む）、FFmpegKit等の第三者ライブラリ＝各ライセンスを分離維持する形です。LGPL-3.0はライブラリを利用するアプリ全体を自動的にLGPLにするものではありません。ただし配布時には、ライセンス通知、ライセンス本文の同梱、ライブラリのソース入手方法の案内、改変・再リンクに関する条件を満たす必要があります。FFmpegKitはJamaisMagic版MAIN 6.1.4（LGPL-3.0、バイナリ実物検証済み）を使用します。

## FFmpegKit（LGPL）のソース入手と差し替え
- 配布元リポジトリ／ビルド手順: https://github.com/JamaisMagic/ffmpeg-kit-16KB （POMの `<url>` およびSCM記載先。ビルドスクリプトと16KB対応手順を含む）
- 上流FFmpegKitのソース案内: https://github.com/arthenica/ffmpeg-kit/wiki/Source （AAR内 `source.txt` の案内先。FFmpeg本体および同梱外部ライブラリの対応ソース入手先）
- Maven Central: `io.github.jamaismagic.ffmpeg:ffmpeg-kit-main-full-16kb:6.1.4`（SHA-256 `9a0261ce4bfea1d91769fe4517f9137123db023a6b2c0a22f16e9f1e8ecbc07e`）
- ライセンス全文: LGPL-3.0全文を `licenses/LGPL-3.txt`、GPL-3.0全文を `licenses/GPL-3.txt` に同梱（LGPL-3.0はGPL-3.0を参照するため両方を同梱）。AAR同梱の外部ライブラリ約42件のライセンス文書はAAR内の `res/raw/license_*.txt` にある。
- 改変／差し替え（再リンク）: `libffmpegkit.so` はFFmpeg本体ライブラリ等へ動的リンクしており（DT_NEEDED確認済み）、ライブラリの差し替えは `.so` 置換＋再ビルド＋再署名で可能です。署名済みAPKのその場差し替えはできません。
- 注意: AAR内 `source.txt` 末尾には上流テンプレートの「GPL v3.0」定型文が残りますが、バイナリのconfigureおよびライセンス文字列の実測ではLGPLビルドであることを確認しています。32ビットABIの `libc++_shared.so` は0x1000アライメントのため、4ABIを維持する場合は16KB対応版への置換要否を別途確認してください。
- `libavdevice` スタブ置換（0.4.5-beta以降）: JamaisMagic FFmpegKit 6.1.4 AAR同梱の `libavdevice.so`（`arm64-v8a` / `x86` / `x86_64`）および `libavdevice_neon.so`（`armeabi-v7a`）は未定義の `PLATFORM_hid_*` 17シンボルを含むため、`libffmpegkit*.so` の `dlopen` が失敗します。Auralisはキャプチャ/出力デバイス機能を使用しないため、CMakeでビルドした最小スタブ（`app/src/main/cpp/avdevice_stub.c` / `avdevice_stub.map`、本体Apache-2.0、`LIBAVDEVICE_60` バージョン付き10シンボルを提供、16KBアライメント済み）で置換しています。FFmpegKit本体および他ライブラリは変更していません。

## アイコン
ランチャーアイコン（`mipmap-*/ic_launcher.png`）は開発者（mahirugame）がAIで生成したものです。操作ボタン等のUIアイコンはコード内のベクター定義（ImageVectorのパスデータ）で、外部画像ファイルの新規追加はありませんでした。通知用ベクター等の出典記録はソース内に見つかっていません。
操作アイコンはコード内ImageVector定義（外部画像ファイルなし、新規AI生成素材なし）で、表示は図＋短い文字ラベルの併記を基本とし、標準操作（再生等）のみ図中心です。
