#!/usr/bin/env bash
# PC上で実行するUSBエンジンのテスト(実機不要)。LIBUSB=libusbのソースの場所
set -e
cd "$(dirname "$0")"
L=${LIBUSB:-/tmp/libusb}
[ -f "$L/libusb/libusb.h" ] || git clone -q --depth 1 -b v1.0.27 https://github.com/libusb/libusb.git "$L"
gcc -g -Wall -Wno-unused -fsanitize=address,undefined -I"$L/libusb" -Istub usb_test.c -lpthread -lm -o /tmp/usb_test
timeout 60 /tmp/usb_test
