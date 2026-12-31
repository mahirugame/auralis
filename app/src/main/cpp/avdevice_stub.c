/*
 * Minimal libavdevice stub for Auralis (LGPL-3.0 FFmpegKit 6.1.4 workaround).
 *
 * JamaisMagic ffmpeg-kit-main-full-16kb:6.1.4 ships libavdevice.so / libavdevice_neon.so
 * with 17 undefined PLATFORM_hid_* symbols, causing dlopen failure whenever
 * FFmpegKit.executeWithArguments() is invoked.
 *
 * Auralis does not use FFmpeg input/output capture devices; it only invokes file-based
 * decoding/analysis. This stub exports the exact 10 @LIBAVDEVICE_60 symbols referenced
 * by libffmpegkit.so / libffmpegkit_armv7a_neon.so so the dynamic linker succeeds cleanly.
 */
#include <errno.h>
#include <stddef.h>

void avdevice_register_all(void) {}

unsigned avdevice_version(void) {
    /* FFmpeg 6.1 libavdevice 60.3.100 */
    return (60U << 16) | (3U << 8) | 100U;
}

const char *avdevice_configuration(void) {
    return "";
}

const void *av_input_audio_device_next(const void *d) {
    (void)d;
    return NULL;
}

const void *av_input_video_device_next(const void *d) {
    (void)d;
    return NULL;
}

int avdevice_list_input_sources(const void *d, const char *device_name,
                                void *device_options, void **device_list) {
    (void)d;
    (void)device_name;
    (void)device_options;
    if (device_list) *device_list = NULL;
    return -ENOSYS;
}

void avdevice_free_list_devices(void **device_list) {
    if (device_list) *device_list = NULL;
}

const void *av_output_audio_device_next(const void *d) {
    (void)d;
    return NULL;
}

const void *av_output_video_device_next(const void *d) {
    (void)d;
    return NULL;
}

int avdevice_list_output_sinks(const void *d, const char *device_name,
                               void *device_options, void **device_list) {
    (void)d;
    (void)device_name;
    (void)device_options;
    if (device_list) *device_list = NULL;
    return -ENOSYS;
}
