cmake_minimum_required(VERSION 3.22)
project(auralisusb C)
add_link_options("-Wl,-z,max-page-size=16384")
include(FetchContent)
FetchContent_Declare(libusb GIT_REPOSITORY https://github.com/libusb/libusb.git GIT_TAG v1.0.27)
FetchContent_MakeAvailable(libusb)
set(L ${libusb_SOURCE_DIR}/libusb)
add_library(usb1.0 SHARED ${L}/core.c ${L}/descriptor.c ${L}/hotplug.c ${L}/io.c ${L}/strerror.c ${L}/sync.c
  ${L}/os/events_posix.c ${L}/os/threads_posix.c ${L}/os/linux_usbfs.c ${L}/os/linux_netlink.c)
target_link_options(usb1.0 PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
target_include_directories(usb1.0 PUBLIC ${L} PRIVATE ${L}/os ${libusb_SOURCE_DIR}/android)
target_link_libraries(usb1.0 PRIVATE log)
add_library(auralisusb SHARED usb.c)
target_link_options(auralisusb PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
target_link_libraries(auralisusb usb1.0)

# JamaisMagic FFmpegKit 6.1.4同梱のlibavdevice*.so（PLATFORM_hid_*欠落）を
# 最小スタブで置換する。armeabi-v7aのみlibffmpegkit_armv7a_neon.soがlibavdevice_neon.soを要求する。
if(ANDROID_ABI STREQUAL "armeabi-v7a")
  set(AVDEVICE_TARGET avdevice_neon)
else()
  set(AVDEVICE_TARGET avdevice)
endif()
add_library(${AVDEVICE_TARGET} SHARED avdevice_stub.c)
target_link_options(${AVDEVICE_TARGET} PRIVATE
  "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/avdevice_stub.map"
  "-Wl,-z,max-page-size=16384"
  "-Wl,-z,common-page-size=16384"
)
set_target_properties(${AVDEVICE_TARGET} PROPERTIES
  LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/avdevice_stub.map"
)
