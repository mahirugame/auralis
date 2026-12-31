/* UAC1/UAC2 isochronous output. One device at a time. */
#include <jni.h>
#include <libusb.h>
#include <pthread.h>
#include <string.h>
#include <stdint.h>
#include <stdatomic.h>
#include <sys/resource.h>
#define RING (1<<23)
#define NX 4
#define NP 64
static libusb_context *ctx; static libusb_device_handle *h;
static struct libusb_transfer *xf[NX], *fbx;
static unsigned char ring[RING], buf[NX][NP*3072], fbb[64];
static size_t rd, wr; static pthread_mutex_t mx = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t ctrl_mx = PTHREAD_MUTEX_INITIALIZER;
static pthread_t th; static _Atomic int run, paused, active; static long long played;
static int acn = -1, ifn, frame, rate, pps, maxp, sub, ch, raw; static double fpp, acc;
static int devres, mono2; static uint32_t seed = 1;
static int lens[NX], threaded, dop, phase; static _Atomic int errors;
static _Atomic int broken; static size_t verified; static int prevs[2], jumps[2], seen;
/* 形式の取り違えはノイズになる。振幅が半分を超えて急変する割合が高ければ異常(1)、合格(2) */
static int guard(int32_t v) {
    int c = mono2 ? 0 : seen & 1;
    int64_t d = (int64_t)v - prevs[c]; prevs[c] = v;
    if (d > INT32_MAX || d < -(int64_t)INT32_MAX) jumps[c]++;
    if (++seen < 512) return 0;
    int bad = jumps[0] > 38 || jumps[1] > 38;
    seen = jumps[0] = jumps[1] = 0;
    return bad ? 1 : 2;
}
/* n フレーム分を作る。不足分は無音。DoPは無音も含めてマーカーをここで付け直す */
static size_t fill(unsigned char *d, size_t n) {
    size_t have = broken ? 0 : (verified - rd) / frame, take = paused ? 0 : have < n ? have : n;
    for (size_t k = 0; k < take * frame; k++) d[k] = ring[(rd + k) % RING];
    rd += take * frame;
    memset(d + take * frame, raw ? 0x69 : 0, (n - take) * frame);
    for (size_t f = 0; dop && f < n; f++) {
        for (int c = 0; c < ch; c++) {
            unsigned char *u = d + f * frame + c * sub;
            if (f >= take) u[sub - 3] = u[sub - 2] = 0x69;
            u[sub - 1] = phase ? 0xFA : 0x05;
        }
        phase ^= 1;
    }
    return take;
}

static void LIBUSB_CALL done(struct libusb_transfer *t) {
    int i = (int)(intptr_t)t->user_data, total = 0;
    if (t->status == LIBUSB_TRANSFER_NO_DEVICE) broken = 1;
    else if (t->status == LIBUSB_TRANSFER_ERROR || t->status == LIBUSB_TRANSFER_STALL) { if (++errors > 64) broken = 1; }
    else errors = 0;
    if (!run || t->status == LIBUSB_TRANSFER_NO_DEVICE) { atomic_fetch_sub(&active, 1); return; }
    pthread_mutex_lock(&mx);
    played += lens[i]; lens[i] = 0;
    for (int p = 0; p < NP; p++) {
        acc += fpp; int n = (int)acc; acc -= n;
        if (n * frame > maxp) n = maxp / frame;
        lens[i] += fill(t->buffer + total, n);
        t->iso_packet_desc[p].length = n * frame; total += n * frame;
    }
    pthread_mutex_unlock(&mx);
    t->length = total;
    if (libusb_submit_transfer(t)) { atomic_fetch_sub(&active, 1); broken = 1; }
}
static void LIBUSB_CALL feedback(struct libusb_transfer *t) {
    if (!run || t->status == LIBUSB_TRANSFER_NO_DEVICE) { atomic_fetch_sub(&active, 1); return; }
    struct libusb_iso_packet_descriptor *d = &t->iso_packet_desc[0];
    if (t->status == LIBUSB_TRANSFER_COMPLETED && d->status == LIBUSB_TRANSFER_COMPLETED && d->actual_length >= 3) {
        uint32_t v = fbb[0] | fbb[1] << 8 | fbb[2] << 16;
        if (d->actual_length == 4) v |= (uint32_t)fbb[3] << 24;
        double f = d->actual_length == 4 ? v / 65536.0 : v / 16384.0;
        f *= (pps > 1000 ? 8000.0 : 1000.0) / pps;
        double nominal = (double)rate / pps;
        if (f > nominal * 0.9 && f < nominal * 1.1) fpp = f;
    }
    if (libusb_submit_transfer(t)) atomic_fetch_sub(&active, 1);
}
static void *loop(void *a) {
    struct timeval tv = {0, 100000};
    setpriority(PRIO_PROCESS, 0, -16); /* 音声用の優先度 */
    while (run || active > 0) libusb_handle_events_timeout(ctx, &tv);
    return a;
}
static void stop(void) {
    pthread_mutex_lock(&ctrl_mx);
    if (!h) { pthread_mutex_unlock(&ctrl_mx); return; }
    run = 0;
    for (int i = 0; i < NX; i++) if (xf[i]) libusb_cancel_transfer(xf[i]);
    if (fbx) libusb_cancel_transfer(fbx);
    if (threaded) pthread_join(th, NULL); else loop(NULL);
    threaded = 0;
    for (int i = 0; i < NX; i++) { libusb_free_transfer(xf[i]); xf[i] = NULL; }
    libusb_free_transfer(fbx); fbx = NULL;
    libusb_set_interface_alt_setting(h, ifn, 0);
    libusb_release_interface(h, ifn);
    if (acn >= 0) libusb_release_interface(h, acn);
    acn = -1;
    libusb_close(h); h = NULL; libusb_exit(ctx); ctx = NULL;
    pthread_mutex_unlock(&ctrl_mx);
}
static unsigned char units[256][24];
static int set_clock(int id, int ac, unsigned char *r, int depth) {
    unsigned char *u = units[id & 255], g[4] = {0};
    if (depth > 4) return 0;
    if (u[2] == 0x0B) { /* selector: 使える入力を順に試す */
        for (unsigned char pin = 1; pin <= u[4] && 4 + pin < 24; pin++) {
            libusb_control_transfer(h, 0x21, 1, 0x0100, id << 8 | ac, &pin, 1, 1000);
            unsigned char now = 0;
            if (libusb_control_transfer(h, 0xA1, 1, 0x0100, id << 8 | ac, &now, 1, 1000) == 1 && now != pin) continue;
            if (set_clock(u[4 + pin], ac, r, depth + 1)) return 1;
        }
        return 0;
    }
    if (u[2] == 0x0C) return set_clock(u[4], ac, r, depth + 1);
    if (u[2] != 0x0A) return 0;
    libusb_control_transfer(h, 0x21, 1, 0x0100, id << 8 | ac, r, 4, 1000); /* 固定クロックは失敗してよい */
    return libusb_control_transfer(h, 0xA1, 1, 0x0100, id << 8 | ac, g, 4, 1000) == 4 && !memcmp(g, r, 4);
}
/* returns bytes per sample slot (2..4), or negative on failure */
static void *loop(void *a);
static int start(int fd, int hz, int channels, int bits, int mode) {
    stop();
    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);
    if (libusb_init(&ctx)) return -1;
    if (libusb_wrap_sys_device(ctx, fd, &h)) { libusb_exit(ctx); ctx = NULL; h = NULL; return -2; }
    int err = -3;
    struct libusb_config_descriptor *c;
    if (libusb_get_active_config_descriptor(libusb_get_device(h), &c)) goto fail0;
    memset(units, 0, sizeof units);
    int bres = 0, link = 0, one_rate = 0, ac = -1, clock = -1, alt = -1, uac2 = 0, ep = 0, fbep = 0, interval = 1, best = 0;
    for (int i = 0; i < c->bNumInterfaces; i++)
        for (int a = 0; a < c->interface[i].num_altsetting; a++) {
            const struct libusb_interface_descriptor *d = &c->interface[i].altsetting[a];
            if (d->bInterfaceClass != 1) continue;
            const unsigned char *x = d->extra, *end = x + d->extra_length;
            int v2 = d->bInterfaceProtocol == 0x20, ss = 0, res = 0, nch = 0, pcm = 0, rawfmt = 0, term = 0, nrate = -1, has = 0;
            for (; x + 3 <= end && x[0] >= 3 && x + x[0] <= end; x += x[0]) {
                if (x[1] != 0x24) continue;
                if (d->bInterfaceSubClass == 1) {
                    ac = d->bInterfaceNumber;
                    if (v2 && x[0] >= 5 && x[2] >= 2 && x[2] <= 0x0C) memcpy(units[x[3]], x, x[0] < 24 ? x[0] : 24);
                }
                else if (x[2] == 1) {
                    if (x[0] >= 4) term = x[3];
                    if (v2 && x[0] >= 11) { pcm = x[6] & 1; rawfmt = x[9] & 0x80; nch = x[10]; }
                    else if (!v2 && x[0] >= 7) pcm = x[5] == 1 && x[6] == 0;
                } else if (x[2] == 2) {
                    if (v2 && x[0] >= 6) { ss = x[4]; res = x[5]; }
                    else if (!v2 && x[0] >= 7) {
                        nch = x[4]; ss = x[5]; res = x[6];
                        if (x[0] >= 8) { nrate = x[7]; for (int k = 0; k < x[7] && 10 + 3 * k < x[0]; k++)
                            if ((x[8 + 3*k] | x[9 + 3*k] << 8 | x[10 + 3*k] << 16) == hz) has = 1; }
                    }
                }
            }
            if (d->bInterfaceSubClass != 2 || nch != channels || ss < 2 || ss > 4) continue;
            if (mode == 1 ? !(rawfmt && ss == 4) : !(pcm && (mode != 2 || res >= 24))) continue;
            if (ss < best || (ss == best && res <= bres)) continue;
            if (!v2 && nrate > 0 && !has) continue;
            int out = 0, in = 0, iv = 1, mp = 0, synch = 0, async = 0;
            for (int e = 0; e < d->bNumEndpoints; e++) {
                const struct libusb_endpoint_descriptor *p = &d->endpoint[e];
                if ((p->bmAttributes & 3) != 1) continue;
                if (!(p->bEndpointAddress & 0x80)) { synch = p->bSynchAddress; async = ((p->bmAttributes >> 2) & 3) == 1; out = p->bEndpointAddress; iv = p->bInterval; mp = (p->wMaxPacketSize & 0x7ff) * (1 + ((p->wMaxPacketSize >> 11) & 3)); }
            }
            /* 明示的フィードバック(usage=01)か、データ側が指すsync endpointだけを使う */
            for (int e = 0; async && e < d->bNumEndpoints; e++) {
                const struct libusb_endpoint_descriptor *p = &d->endpoint[e];
                if ((p->bmAttributes & 3) == 1 && (p->bEndpointAddress & 0x80) &&
                    ((p->bmAttributes & 0x30) == 0x10 || p->bEndpointAddress == synch)) in = p->bEndpointAddress;
            }
            if (!out) continue;
            if (iv < 1 || iv > 16) continue;
            int per = (libusb_get_device_speed(libusb_get_device(h)) >= LIBUSB_SPEED_HIGH ? 8000 : 1000) >> (iv - 1);
            if (per <= 0 || (hz + per - 1) / per * channels * ss > (mp > 3072 ? 3072 : mp)) continue;
            best = ss; bres = res; ifn = d->bInterfaceNumber; alt = d->bAlternateSetting; ep = out; fbep = in; interval = iv; maxp = mp > 3072 ? 3072 : mp; uac2 = v2; link = term; one_rate = nrate == 1 && has;
        }
    libusb_free_config_descriptor(c);
    if (alt < 0) goto fail0;
    libusb_set_auto_detach_kernel_driver(h, 1);
    if (ac >= 0) { if (libusb_claim_interface(h, ac)) { err = -5; goto fail0; } acn = ac; }
    if (libusb_claim_interface(h, ifn)) { err = -6; goto fail0; }
    if (libusb_set_interface_alt_setting(h, ifn, alt)) { err = -7; goto fail1; }
    unsigned char r[4] = {hz, hz >> 8, hz >> 16, hz >> 24};
    if (uac2) {
        unsigned char *t = units[link & 255];
        clock = t[2] == 2 && t[0] > 7 ? t[7] : t[2] == 3 && t[0] > 8 ? t[8] : -1;
        for (int k = 0; clock < 0 && k < 256; k++) if (units[k][2] == 0x0A) clock = k; /* 端子情報が無い場合 */
        if (clock < 0 || !set_clock(clock, ac, r, 0)) { err = -8; goto fail1; }
    } else {
        if (libusb_control_transfer(h, 0x22, 1, 0x0100, ep, r, 3, 1000) != 3 && !one_rate) { err = -8; goto fail1; }
        unsigned char g[3];
        if (libusb_control_transfer(h, 0xA2, 0x81, 0x0100, ep, g, 3, 1000) == 3 && memcmp(g, r, 3)) { err = -8; goto fail1; }
    }
    int high = libusb_get_device_speed(libusb_get_device(h)) >= LIBUSB_SPEED_HIGH;
    int shift = interval < 1 ? 0 : interval > 16 ? 15 : interval - 1;
    pps = (high ? 8000 : 1000) >> shift;
    rate = hz; ch = channels; sub = best; devres = bres > 0 && bres <= 8 * best ? bres : 8 * best; raw = mode == 1; dop = mode == 2; phase = 0; errors = 0; frame = sub * ch; fpp = (double)hz / pps; acc = 0;
    if (pps <= 0 || (hz + pps - 1) / pps * frame > maxp) { err = -9; goto fail1; }
    rd = wr = 0; verified = 0; seen = jumps[0] = jumps[1] = 0; played = 0; paused = 1; run = 1; active = 0; broken = 0;
    for (int i = 0; i < NX && !broken; i++) {
        if (!(xf[i] = libusb_alloc_transfer(NP))) { broken = 1; break; }
        lens[i] = 0;
        libusb_fill_iso_transfer(xf[i], h, ep, buf[i], 0, NP, done, (void *)(intptr_t)i, 1000);
        int total = 0;
        for (int p = 0; p < NP; p++) { xf[i]->iso_packet_desc[p].length = (int)fpp * frame; total += (int)fpp * frame; }
        fill(buf[i], total / frame); xf[i]->length = total;
        if (libusb_submit_transfer(xf[i])) broken = 1; else atomic_fetch_add(&active, 1);
    }
    if (fbep && !broken) {
        if (!(fbx = libusb_alloc_transfer(1))) broken = 1;
        else {
            libusb_fill_iso_transfer(fbx, h, fbep, fbb, high ? 4 : 3, 1, feedback, NULL, 1000);
            fbx->iso_packet_desc[0].length = high ? 4 : 3;
            if (libusb_submit_transfer(fbx)) broken = 1; else atomic_fetch_add(&active, 1);
        }
    }
    if (!broken && !pthread_create(&th, NULL, loop, NULL)) threaded = 1;
    if (broken || !threaded) { stop(); return -4; }
    return sub;
fail1: libusb_release_interface(h, ifn);
fail0: if (acn >= 0) libusb_release_interface(h, acn);
    acn = -1; libusb_close(h); h = NULL; libusb_exit(ctx); ctx = NULL; return err;
}
#define J(r, n) JNIEXPORT r JNICALL Java_app_auralis_Usb_##n
J(jint, open)(JNIEnv *e, jobject o, jint fd, jint hz, jint c, jint bits, jint mode) {
    mono2 = 0;
    int r = start(fd, hz, c, bits, mode);
    if (r == -3 && c == 1 && mode == 0) { r = start(fd, hz, 2, bits, mode); mono2 = r > 0; }
    return r;
}
J(void, close)(JNIEnv *e, jobject o) { stop(); }
J(void, pause)(JNIEnv *e, jobject o, jboolean p) { paused = p; }
J(void, flush)(JNIEnv *e, jobject o) {
    pthread_mutex_lock(&ctrl_mx);
    pthread_mutex_lock(&mx); rd = wr; verified = wr; seen = jumps[0] = jumps[1] = 0; played = 0; memset(lens, 0, sizeof lens); pthread_mutex_unlock(&mx);
    /* 送信済みの古い音を取り消す。コールバックが無音/新しいデータで再送する */
    for (int i = 0; h && i < NX; i++) if (xf[i]) libusb_cancel_transfer(xf[i]);
    pthread_mutex_unlock(&ctrl_mx);
}
J(jlong, played)(JNIEnv *e, jobject o) {
    pthread_mutex_lock(&mx); long long v = played; pthread_mutex_unlock(&mx); return v;
}
J(jboolean, pending)(JNIEnv *e, jobject o) {
    pthread_mutex_lock(&mx);
    int left = verified - rd >= (size_t)(frame ? frame : 1);
    for (int i = 0; i < NX; i++) left |= lens[i] > 0; /* 転送中も未再生 */
    pthread_mutex_unlock(&mx);
    return left && !broken;
}
/* in: 1サンプルのバイト数。gainは下げるだけ(1でそのまま)。DSD/DoPには掛けない。戻り値は消費バイト数 */
J(jint, write)(JNIEnv *e, jobject o, jobject bb, jint off, jint len, jint in, jboolean isFloat, jfloat gain) {
    if (!h || broken) return -1;
    const unsigned char *base = (*e)->GetDirectBufferAddress(e, bb);
    if (!base || off < 0 || len < 0 || (jlong)off + len > (*e)->GetDirectBufferCapacity(e, bb) || in < 2 || in > 4) return -2;
    const unsigned char *s = base + off;
    int used = 0;
    pthread_mutex_lock(&mx);
    if (frame <= 0 || sub <= 0) { pthread_mutex_unlock(&mx); return -1; }
    while (!broken && used + in <= len && RING - (wr - rd) >= (size_t)(sub * (mono2 + 1)) && wr - rd < (size_t)(rate / 2) * frame) {
        int32_t v = 0;
        if (isFloat) {
            float f; memcpy(&f, s + used, 4); if (!(f == f)) f = 0; if (f > 4 || f < -4) { broken = 1; break; }
            double scaled = (double)f * 2147483648.0;
            v = scaled >= (double)INT32_MAX ? INT32_MAX : scaled <= (double)INT32_MIN ? INT32_MIN : (int32_t)scaled;
        }
        /* 入力幅に合わせて左寄せする。16bit入力を24/32bit枠へ送るときの振幅不一致（ノイズの主因候補）を防ぐ */
        else for (int k = 0; k < in; k++) v |= (uint32_t)s[used + k] << (8 * (4 - in + k));
        /* 追加の左寄せは不要(上のループで既に32bit枠へ左寄せ済み)。二重シフトは符号付きUBSanエラーと24/32bit枠での無音化を招くため除去 */
        int g = raw || dop ? 2 : guard(v);
        if (g == 1) { broken = 1; break; }
        if (gain >= 0 && gain < 1 && !raw && !dop) v = (int32_t)(v * (double)gain);
        /* 桁が失われる場合だけTPDFディザ。そうでなければ値をそのまま送る */
        /* gain=1で桁落ちも無い場合はディザしない（二重ディザによる低レベルノイズを避ける） */
        if (!raw && !dop && devres > 0 && devres < 32 && ((gain >= 0 && gain < 1) || ((uint32_t)v & (((uint32_t)1 << (32 - devres)) - 1)))) {
            int64_t lsb = (int64_t)1 << (32 - devres), q = v;
            seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; int64_t a = seed % lsb;
            seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; q += a - (int64_t)(seed % lsb) + lsb / 2;
            if (q > INT32_MAX) q = INT32_MAX;
            if (q < INT32_MIN) q = INT32_MIN;
            v = (int32_t)((uint32_t)q & ~(uint32_t)(lsb - 1));
        }
        for (int n = 0; n <= mono2; n++) {
            for (int k = 0; k < sub; k++) ring[(wr + k) % RING] = (uint32_t)v >> (8 * (4 - sub + k));
            wr += sub;
        }
        if (g == 2) verified = wr;
        used += in;
    }
    pthread_mutex_unlock(&mx);
    if (broken) return -3;
    return used;
}
