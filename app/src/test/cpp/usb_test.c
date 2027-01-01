/* usb.c をlibusbの代役と一緒にビルドする */
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include "../../main/cpp/usb.c"
static int allocs, frees, submits, cancels, fail_alloc, fail_submit, uac1_fail, sel = 1, good_source = 11;
static struct libusb_transfer *q[8]; static int cancelled[8], speed = LIBUSB_SPEED_HIGH;
static pthread_mutex_t q_mx = PTHREAD_MUTEX_INITIALIZER;
/* UAC2: 端子1 -> selector 9 -> source 10/11 */
static unsigned char ac2[] = {17,0x24,2,1, 1,1,0,9, 0,0,0,0,0,0,0,0,0, 8,0x24,0x0A,10,1,1,0,0, 8,0x24,0x0A,11,1,1,0,0, 9,0x24,0x0B,9,2,10,11,3,0};
static unsigned char as2[] = {16,0x24,1,1,0,1,1,0,0,0,2,0,0,0,0,0, 6,0x24,2,1,4,32};
static unsigned char as1[] = {7,0x24,1,1,1,1,0, 14,0x24,2,1,2,2,16,2, 0x44,0xAC,0, 0x80,0xBB,0};
static struct libusb_endpoint_descriptor eps[3];
static struct libusb_interface_descriptor id[2];
static struct libusb_interface ifs[2] = {{&id[0], 1}, {&id[1], 1}};
static struct libusb_config_descriptor cfg = {.bNumInterfaces = 2, .interface = ifs};
static void device(int v2) {
    eps[0] = (struct libusb_endpoint_descriptor){.bEndpointAddress = 0x01, .bmAttributes = 0x05, .wMaxPacketSize = 392, .bInterval = 1};
    eps[1] = (struct libusb_endpoint_descriptor){.bEndpointAddress = 0x82, .bmAttributes = 0x21, .bInterval = 1}; /* 暗黙FB: 使わない */
    eps[2] = (struct libusb_endpoint_descriptor){.bEndpointAddress = 0x81, .bmAttributes = 0x11, .bInterval = 1};
    id[0] = (struct libusb_interface_descriptor){.bInterfaceClass = 1, .bInterfaceSubClass = 1, .bInterfaceProtocol = v2 ? 0x20 : 0,
        .extra = v2 ? ac2 : NULL, .extra_length = v2 ? sizeof ac2 : 0};
    id[1] = (struct libusb_interface_descriptor){.bInterfaceNumber = 1, .bAlternateSetting = 1, .bInterfaceClass = 1, .bInterfaceSubClass = 2,
        .bInterfaceProtocol = v2 ? 0x20 : 0, .bNumEndpoints = 3, .endpoint = eps, .extra = v2 ? as2 : as1, .extra_length = v2 ? sizeof as2 : sizeof as1};
}
int libusb_set_option(libusb_context *c, enum libusb_option o, ...) { return 0; }
int libusb_init(libusb_context **c) { *c = (void *)1; return 0; }
void libusb_exit(libusb_context *c) {}
int libusb_wrap_sys_device(libusb_context *c, intptr_t fd, libusb_device_handle **d) { *d = (void *)1; return 0; }
libusb_device *libusb_get_device(libusb_device_handle *d) { return (void *)1; }
int libusb_get_active_config_descriptor(libusb_device *d, struct libusb_config_descriptor **c) { *c = &cfg; return 0; }
void libusb_free_config_descriptor(struct libusb_config_descriptor *c) {}
int libusb_set_auto_detach_kernel_driver(libusb_device_handle *d, int e) { return 0; }
int libusb_claim_interface(libusb_device_handle *d, int i) { return 0; }
int libusb_release_interface(libusb_device_handle *d, int i) { return 0; }
int libusb_set_interface_alt_setting(libusb_device_handle *d, int i, int a) { return 0; }
void libusb_close(libusb_device_handle *d) {}
int libusb_get_device_speed(libusb_device *d) { return speed; }
int libusb_control_transfer(libusb_device_handle *d, uint8_t type, uint8_t req, uint16_t val, uint16_t idx, unsigned char *p, uint16_t n, unsigned int t) {
    static unsigned char rate_[4];
    if (type == 0x22) { if (uac1_fail) return -9; memcpy(rate_, p, 3); return 3; }
    if (type == 0xA2) { memcpy(p, rate_, 3); return 3; }
    int unit = idx >> 8;
    if (unit == 9) { if (type == 0x21) sel = p[0]; else p[0] = sel; return 1; }
    if (type == 0x21) { if (unit == good_source) memcpy(rate_, p, 4); return unit == good_source ? 4 : -9; }
    if (unit != good_source) memset(p, 0, 4); else memcpy(p, rate_, 4);
    return 4;
}
struct libusb_transfer *libusb_alloc_transfer(int n) {
    if (fail_alloc && allocs + 1 >= fail_alloc) return NULL;
    allocs++; return calloc(1, sizeof(struct libusb_transfer) + n * sizeof(struct libusb_iso_packet_descriptor));
}
void libusb_free_transfer(struct libusb_transfer *t) { if (t) { frees++; free(t); } }
int libusb_submit_transfer(struct libusb_transfer *t) {
    if (fail_submit && ++submits >= fail_submit) return -1;
    pthread_mutex_lock(&q_mx);
    for (int i = 0; i < 8; i++) if (!q[i]) { cancelled[i] = 0; q[i] = t; pthread_mutex_unlock(&q_mx); return 0; }
    pthread_mutex_unlock(&q_mx);
    return -1;
}
int libusb_cancel_transfer(struct libusb_transfer *t) {
    pthread_mutex_lock(&q_mx);
    for (int i = 0; i < 8; i++) if (q[i] == t) { cancelled[i] = 1; cancels++; }
    pthread_mutex_unlock(&q_mx);
    return 0;
}
/* 取り消された転送だけを完了させる */
int libusb_handle_events_timeout(libusb_context *c, struct timeval *tv) {
    struct libusb_transfer *done_list[8]; int n = 0;
    pthread_mutex_lock(&q_mx);
    for (int i = 0; i < 8; i++) if (q[i] && cancelled[i]) { done_list[n++] = q[i]; q[i] = NULL; cancelled[i] = 0; }
    pthread_mutex_unlock(&q_mx);
    for (int i = 0; i < n; i++) { done_list[i]->status = LIBUSB_TRANSFER_CANCELLED; done_list[i]->callback(done_list[i]); }
    usleep(1000); return 0;
}
#define CALL(n) Java_app_auralis_Usb_##n
static void reset(int v2) { stop(); pthread_mutex_lock(&q_mx); memset(q, 0, sizeof q); memset(cancelled, 0, sizeof cancelled); pthread_mutex_unlock(&q_mx); allocs = frees = submits = cancels = fail_alloc = fail_submit = uac1_fail = 0; sel = 1; device(v2); }
static long size;
static void *addr(JNIEnv *e, jobject o) { return o; }
static jlong capacity(JNIEnv *e, jobject o) { return size; }
static const struct N fake = {addr, capacity}; static JNIEnv env = &fake;
static void *flusher(void *p) { (void)p; for (int k = 0; k < 50; k++) { CALL(flush)(&env, 0); usleep(200); } return NULL; }
static _Atomic int stress_stop;
static unsigned char stress_pcm[4096];
static void *writer_stress(void *p) {
    (void)p;
    while (!stress_stop) {
        (void)CALL(write)(&env, 0, stress_pcm, 0, (jint)sizeof stress_pcm, 2, 0, 1.0f);
        usleep(20);
    }
    return NULL;
}
static void *flusher_stress(void *p) {
    (void)p;
    while (!stress_stop) {
        CALL(flush)(&env, 0);
        CALL(mute)(&env, 0, 1);
        (void)CALL(underruns)(&env, 0);
        (void)CALL(underrunsRecent)(&env, 0);
        CALL(mute)(&env, 0, 0);
        CALL(resetUnderrunsRecent)(&env, 0);
        usleep(50);
    }
    return NULL;
}
int main(void) {
    reset(1); assert(start(3, 96000, 2, 24, 0) == 4); assert(sel == 2); assert(fbx && fbx->endpoint == 0x81);
    lens[0] = 10; assert(CALL(pending)(0, 0)); lens[0] = 0; assert(!CALL(pending)(0, 0));
    CALL(flush)(0, 0); assert(cancels == NX); usleep(20000); assert(active == NX + 1);
    stop(); assert(allocs == frees && !h);
    reset(1); good_source = 99; assert(start(3, 96000, 2, 24, 0) < 0 && !h); good_source = 11;
    reset(1); fail_submit = 3; assert(start(3, 96000, 2, 24, 0) == -4 && !h && allocs == frees);
    reset(1); fail_alloc = 2; assert(start(3, 96000, 2, 24, 0) == -4 && !h && allocs == frees);
    reset(0); assert(start(3, 48000, 2, 16, 0) == 2);
    reset(0); uac1_fail = 1; assert(start(3, 48000, 2, 16, 0) < 0);
    reset(0); assert(start(3, 96000, 2, 16, 0) < 0);
    /* PCM変換: 16/24/32bit/float -> 32bit枠と24bit枠 */
    reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
    unsigned char in16[] = {0x34,0x12}, in24[] = {0x56,0x34,0x12}, in32[] = {0x78,0x56,0x34,0x12}; float half = 0.5f;
#define PUT(p, n, f, g) (size = n, CALL(write)(&env, 0, p, 0, n, n, f, g))
#define OUT(a,b,c,d) do { unsigned char w[] = {a,b,c,d}; for (int k = 0; k < 4; k++) assert(ring[(wr - 4 + k) % RING] == w[k]); } while (0)
    assert(PUT(in16, 2, 0, 1) == 2); OUT(0,0,0x34,0x12);
    assert(PUT(in24, 3, 0, 1) == 3); OUT(0,0x56,0x34,0x12);
    assert(PUT(in32, 4, 0, 1) == 4); OUT(0x78,0x56,0x34,0x12);
    assert(PUT(&half, 4, 1, 1) == 4); OUT(0,0,0,0x40);
    assert(PUT(&half, 4, 1, 4) == 4); OUT(0,0,0,0x40); /* 1超のgainで増えない */
    assert(PUT(NULL, 4, 0, 1) == -2);
    /* DoP: 無音・不足・一時停止・再開・flushを通して交互 */
    reset(1); assert(start(3, 176400, 2, 24, 2) == 4);
    unsigned char out[6 * 8]; int expect = phase;
    for (int round = 0; round < 3; round++) {
        paused = round == 1;
        if (round == 2) { CALL(flush)(&env, 0); unsigned char s[] = {0x11,0x22,0x05}; for (int k = 0; k < 2; k++) PUT(s, 3, 0, 0.1f); }
        pthread_mutex_lock(&mx); expect = phase; fill(out, 3); pthread_mutex_unlock(&mx);
        for (int f = 0; f < 3; f++) for (int c = 0; c < 2; c++) assert(out[f*8 + c*4 + 3] == (((expect + f) & 1) ? 0xFA : 0x05));
        assert(out[2*8 + 1] == 0x69 && out[2*8 + 2] == 0x69);
    }
    /* 切断 -> write失敗 -> 解放 -> 再接続 */
    reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
    { pthread_mutex_lock(&q_mx); struct libusb_transfer *t = q[0]; q[0] = NULL; cancelled[0] = 0; pthread_mutex_unlock(&q_mx);
      t->status = LIBUSB_TRANSFER_NO_DEVICE; t->callback(t); }
    assert(PUT(in16, 2, 0, 1) == -1); CALL(close)(&env, 0); assert(!h && allocs == frees);
    reset(1); assert(start(3, 96000, 2, 24, 0) == 4); stop();
    /* 端から端まで: write -> 転送完了 -> 次のパケットに同じバイト列 */
    reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
    { unsigned char tone[1536]; for (int k = 0; k < 1536; k += 3) { tone[k] = 1; tone[k+1] = 2; tone[k+2] = 3; }
      size = 1536; assert(CALL(write)(&env, 0, tone, 0, 1536, 3, 0, 1) == 1536); CALL(pause)(&env, 0, 0);
      pthread_mutex_lock(&q_mx); struct libusb_transfer *t = q[0]; q[0] = NULL; cancelled[0] = 0; pthread_mutex_unlock(&q_mx);
      t->status = LIBUSB_TRANSFER_COMPLETED; t->callback(t);
      assert(t->buffer[0] == 0 && t->buffer[1] == 1 && t->buffer[2] == 2 && t->buffer[3] == 3); }
    /* アンダーランカウンタ: paused中・十分ありでは増えず、不足時のみ増加する */
    { reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
      assert(CALL(underruns)(&env, 0) == 0);
      assert(CALL(underrunsRecent)(&env, 0) == 0);
      unsigned char o[64];
      paused = 1; pthread_mutex_lock(&mx); fill(o, 4); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 0);
      assert(CALL(underrunsRecent)(&env, 0) == 0);
      unsigned char pcm[64] = {0}; for (int k = 0; k < 64; k += 4) { pcm[k+1] = 1; pcm[k+2] = 2; pcm[k+3] = 3; }
      /* guard を通す十分な正弦波データを入れる */
      static int16_t sine[4096]; for (int k = 0; k < 4096; k++) sine[k] = (int16_t)(sinf((float)k / 20.0f) * 20000);
      size = sizeof sine; assert(CALL(write)(&env, 0, sine, 0, sizeof sine, 2, 0, 1) == sizeof sine);
      paused = 0; pthread_mutex_lock(&mx); assert(fill(o, 4) == 4); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 0);
      assert(CALL(underrunsRecent)(&env, 0) == 0);
      CALL(flush)(&env, 0);
      pthread_mutex_lock(&mx); assert(fill(o, 4) == 0); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 1);
      assert(CALL(underrunsRecent)(&env, 0) == 1);
      pthread_mutex_lock(&mx); assert(fill(o, 4) == 0); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 2);
      assert(CALL(underrunsRecent)(&env, 0) == 2);
      /* 曲切替相当の resetUnderrunsRecent は直近のみ 0 にし、累計は維持する */
      CALL(resetUnderrunsRecent)(&env, 0);
      assert(CALL(underruns)(&env, 0) == 2);
      assert(CALL(underrunsRecent)(&env, 0) == 0);
      pthread_mutex_lock(&mx); assert(fill(o, 4) == 0); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 3);
      assert(CALL(underrunsRecent)(&env, 0) == 1);
      /* flush も直近をリセットし、累計は維持する */
      CALL(flush)(&env, 0);
      assert(CALL(underruns)(&env, 0) == 3);
      assert(CALL(underrunsRecent)(&env, 0) == 0);
      /* -60dB ミュート中は空リングでも underruns / underruns_recent が増えない */
      CALL(mute)(&env, 0, 1);
      pthread_mutex_lock(&mx); assert(fill(o, 4) == 0); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 3);
      assert(CALL(underrunsRecent)(&env, 0) == 0);
      CALL(mute)(&env, 0, 0);
      pthread_mutex_lock(&mx); assert(fill(o, 4) == 0); pthread_mutex_unlock(&mx);
      assert(CALL(underruns)(&env, 0) == 4);
      assert(CALL(underrunsRecent)(&env, 0) == 1);
      stop(); }
    /* フルスピードUAC1: 48kHz/16bitで192バイト、44.1kHzで180バイトちょうど */
    speed = LIBUSB_SPEED_FULL;
    reset(0); eps[0].wMaxPacketSize = 192; assert(start(3, 48000, 2, 16, 0) == 2);
    reset(0); eps[0].wMaxPacketSize = 180; assert(start(3, 44100, 2, 16, 0) == 2);
    reset(0); eps[0].wMaxPacketSize = 188; assert(start(3, 48000, 2, 16, 0) == -3);
    speed = LIBUSB_SPEED_HIGH; stop();
    /* 16bit専用DACに24bit音源: 開けて、誤差は2LSB以内 */
    reset(0); assert(CALL(open)(&env, 0, 3, 48000, 2, 24, 0) == 2);
    for (int k = 0; k < 200; k++) {
        unsigned char s24[] = {0x80, 0x34, 0x12}; size = 3; assert(CALL(write)(&env, 0, s24, 0, 3, 3, 0, 1) == 3);
        int got = ring[(wr - 2) % RING] | ring[(wr - 1) % RING] << 8; assert(got >= 0x1233 && got <= 0x1236);
    }
    /* モノラルは左右に複製し、16bit同士は値を変えない */
    reset(0); assert(CALL(open)(&env, 0, 3, 48000, 1, 16, 0) == 2);
    { unsigned char m[] = {0x34, 0x12}; size = 2; assert(CALL(write)(&env, 0, m, 0, 2, 2, 0, 1) == 2);
      for (int k = 0; k < 4; k++) assert(ring[(wr - 4 + k) % RING] == (k % 2 ? 0x12 : 0x34)); }
    /* 32bit / 768kHz はそのまま通る */
    reset(1); eps[0].wMaxPacketSize = 1024; assert(start(3, 768000, 2, 32, 0) == 4);
    { unsigned char s32[] = {0x01, 0x02, 0x03, 0x04}; size = 4; assert(CALL(write)(&env, 0, s32, 0, 4, 4, 0, 1) == 4);
      for (int k = 0; k < 4; k++) assert(ring[(wr - 4 + k) % RING] == k + 1); }
    stop();
    /* 正しい正弦波は通し、floatを16bitと取り違えたデータは1サンプルも送らずに止める */
    { static float fl[4096]; static short sh[4096];
      for (int k = 0; k < 4096; k++) { fl[k] = sinf(k / 20.0f) * 0.8f; sh[k] = (short)(sinf(k / 20.0f) * 26000); }
      reset(1); assert(start(3, 96000, 2, 24, 0) == 4); size = sizeof sh; assert(CALL(write)(&env, 0, sh, 0, sizeof sh, 2, 0, 1) == sizeof sh);
      reset(1); assert(start(3, 96000, 2, 24, 0) == 4); size = sizeof fl; assert(CALL(write)(&env, 0, fl, 0, sizeof fl, 4, 1, 1) == sizeof fl);
      reset(1); assert(start(3, 96000, 2, 24, 0) == 4); size = sizeof fl; assert(CALL(write)(&env, 0, fl, 0, sizeof fl, 2, 0, 1) == -3);
      unsigned char o[32]; paused = 0; pthread_mutex_lock(&mx); assert(fill(o, 4) == 0); pthread_mutex_unlock(&mx);
      for (int k = 0; k < 32; k++) assert(o[k] == 0);
      size = sizeof sh; assert(CALL(write)(&env, 0, sh, 0, 4, 2, 0, 1) < 0); }
    stop();
    /* 回帰: 異常 extra descriptor 境界（短すぎる・残量超過・extra_length=0）でOOB読み取りしない */
    { unsigned char bad_short[] = {2, 0x24};
      unsigned char bad_over[] = {50, 0x24, 1, 1};
      unsigned char bad_nrate[] = {7,0x24,1,1,1,1,0, 10,0x24,2,1,2,2,16,5, 0x44,0xAC};
      reset(0); id[1].extra = bad_short; id[1].extra_length = sizeof bad_short; assert(start(3, 48000, 2, 16, 0) == -3);
      reset(0); id[1].extra = bad_over; id[1].extra_length = sizeof bad_over; assert(start(3, 48000, 2, 16, 0) == -3);
      reset(0); id[1].extra = bad_nrate; id[1].extra_length = sizeof bad_nrate; assert(start(3, 48000, 2, 16, 0) == -3);
      reset(0); id[1].extra = NULL; id[1].extra_length = 0; assert(start(3, 48000, 2, 16, 0) == -3); }
    /* 回帰: bInterval が 0 や 17 以上の異常エンドポイントはシフトUBを起こさず拒否する */
    { reset(1); eps[0].bInterval = 0; assert(start(3, 96000, 2, 24, 0) == -3);
      reset(1); eps[0].bInterval = 17; assert(start(3, 96000, 2, 24, 0) == -3);
      reset(1); eps[0].bInterval = 255; assert(start(3, 96000, 2, 24, 0) == -3); }
    /* 回帰: feedback() の異常ステータス・短パケットは無視し、正常パケットのみ反映する */
    { reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
      double nominal = fpp;
      struct libusb_transfer *ft = fbx;
      fbb[0] = 0xFF; fbb[1] = 0xFF; fbb[2] = 0x0C; fbb[3] = 0x00;
      ft->status = LIBUSB_TRANSFER_ERROR; ft->iso_packet_desc[0].status = LIBUSB_TRANSFER_COMPLETED; ft->iso_packet_desc[0].actual_length = 4;
      feedback(ft); assert(fpp == nominal);
      ft->status = LIBUSB_TRANSFER_COMPLETED; ft->iso_packet_desc[0].status = LIBUSB_TRANSFER_ERROR; ft->iso_packet_desc[0].actual_length = 4;
      feedback(ft); assert(fpp == nominal);
      ft->status = LIBUSB_TRANSFER_COMPLETED; ft->iso_packet_desc[0].status = LIBUSB_TRANSFER_COMPLETED; ft->iso_packet_desc[0].actual_length = 2;
      feedback(ft); assert(fpp == nominal);
      /* 正常 4byte UAC2 feedback: 12.1 samples/uframe = 0x000C199A / 65536 */
      uint32_t fbv = (uint32_t)(12.1 * 65536.0);
      fbb[0] = fbv & 0xFF; fbb[1] = (fbv >> 8) & 0xFF; fbb[2] = (fbv >> 16) & 0xFF; fbb[3] = (fbv >> 24) & 0xFF;
      ft->iso_packet_desc[0].actual_length = 4;
      feedback(ft); assert(fpp > nominal * 1.005 && fpp < nominal * 1.015);
      stop(); }
    /* 回帰: bBitResolution=0 (devres==0) でもシフトUBなしに 8*best へフォールバック */
    { unsigned char as2_zero_res[] = {16,0x24,1,1,0,1,1,0,0,0,2,0,0,0,0,0, 6,0x24,2,1,4,0};
      reset(1); id[1].extra = as2_zero_res; id[1].extra_length = sizeof as2_zero_res;
      assert(start(3, 96000, 2, 24, 0) == 4); assert(devres == 32);
      unsigned char s24[] = {0x12, 0x34, 0x56}; assert(PUT(s24, 3, 0, 0.5f) == 3);
      stop(); }
    /* 回帰: float 境界値（0.99999994f / 1.0f / -1.0f / NaN）でオーバーフロー/UBSanなし */
    { reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
      float near_one = 0.99999994f, pos_one = 1.0f, neg_one = -1.0f, nan_v = NAN;
      assert(PUT(&near_one, 4, 1, 1) == 4); OUT(0x80, 0xFF, 0xFF, 0x7F);
      assert(PUT(&pos_one, 4, 1, 1) == 4); OUT(0xFF, 0xFF, 0xFF, 0x7F);
      assert(PUT(&neg_one, 4, 1, 1) == 4); OUT(0x00, 0x00, 0x00, 0x80);
      assert(PUT(&nan_v, 4, 1, 1) == 4); OUT(0x00, 0x00, 0x00, 0x00);
      stop(); }
    /* 回帰: 並行 flush / stop でもクラッシュ・リーク・デッドロックしない */
    { for (int round = 0; round < 5; round++) {
          reset(1); assert(start(3, 96000, 2, 24, 0) == 4);
          pthread_t ft1; assert(!pthread_create(&ft1, NULL, flusher, NULL));
          usleep(3000); stop(); pthread_join(ft1, NULL);
          assert(!h && allocs == frees);
      } }
    /* 回帰: 並行 write / flush / start / stop ストレス（UAF・デッドロック・リークなし） */
    { for (size_t k = 0; k + 1 < sizeof stress_pcm; k += 2) {
          int16_t v = (int16_t)(sinf((float)k / 20.0f) * 16000.0f);
          stress_pcm[k] = (unsigned char)(v & 0xFF);
          stress_pcm[k + 1] = (unsigned char)((v >> 8) & 0xFF);
      }
      size = (long)sizeof stress_pcm;
      stress_stop = 0;
      pthread_t wt1, wt2, ft2;
      assert(!pthread_create(&wt1, NULL, writer_stress, NULL));
      assert(!pthread_create(&wt2, NULL, writer_stress, NULL));
      assert(!pthread_create(&ft2, NULL, flusher_stress, NULL));
      for (int round = 0; round < 40; round++) {
          reset(1);
          assert(start(3, 96000, 2, 24, 0) == 4);
          (void)CALL(underruns)(&env, 0);
          usleep(200 + (round % 5) * 150);
          stop();
          assert(!h && !ring && allocs == frees);
      }
      stress_stop = 1;
      pthread_join(wt1, NULL);
      pthread_join(wt2, NULL);
      pthread_join(ft2, NULL); }
    puts("USB PASS"); return 0;
}
