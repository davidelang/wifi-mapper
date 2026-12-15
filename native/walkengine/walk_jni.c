#include "walk_bag.h"
#include "walk_engine.h"
#include "walk_place.h"
#include "walk_tri.h"
#include "wm_clock.h"

#include <fcntl.h>
#include <jni.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static jbyteArray bytes_of(JNIEnv *env, uint8_t *p, int n) {
    jbyteArray arr = (*env)->NewByteArray(env, n);
    if (arr == NULL) {
        free(p);
        return NULL;
    }
    if (n > 0) (*env)->SetByteArrayRegion(env, arr, 0, n, (const jbyte *)p);
    free(p);
    return arr;
}

static jlong adopt_walk(JNIEnv *env, Walk *w, int rc, const char *key) {
    (void)env;
    if (rc == WALK_OK && key != NULL) walk_place_bind(w, key);
    if (rc != WALK_OK) return -((jlong)rc);
    {
        int id = walk_handle_add(w);
        if (id < 0) {
            walk_place_unbind(w);
            walk_close(w);
            return -((jlong)WALK_FULL);
        }
        return (jlong)id;
    }
}

JNIEXPORT jlong JNICALL Java_com_davidlang_walkformat_Engine_open(JNIEnv *env, jclass cls, jstring path, jstring header, jlong reserve) {
    const char *cpath;
    const char *cheader;
    Walk *w = NULL;
    int rc;
    (void)cls;
    if (path == NULL || header == NULL) return 0;
    cpath = (*env)->GetStringUTFChars(env, path, NULL);
    cheader = (*env)->GetStringUTFChars(env, header, NULL);
    rc = walk_open(&w, cpath, cheader, (uint64_t)reserve);
    {
        jlong id = adopt_walk(env, w, rc, rc == WALK_OK ? cpath : NULL);
        (*env)->ReleaseStringUTFChars(env, path, cpath);
        (*env)->ReleaseStringUTFChars(env, header, cheader);
        return id;
    }
}

JNIEXPORT jlong JNICALL Java_com_davidlang_walkformat_Engine_openFd(JNIEnv *env, jclass cls, jint fd, jstring key, jstring header, jlong reserve) {
    const char *ckey;
    const char *cheader;
    Walk *w = NULL;
    int owned;
    int rc;
    (void)cls;
    if (header == NULL || key == NULL || fd < 0) return -((jlong)WALK_IO);
    owned = dup(fd);
    if (owned < 0) return -((jlong)WALK_IO);
    ckey = (*env)->GetStringUTFChars(env, key, NULL);
    cheader = (*env)->GetStringUTFChars(env, header, NULL);
    rc = walk_open_fd(&w, owned, cheader, (uint64_t)reserve);
    (*env)->ReleaseStringUTFChars(env, header, cheader);
    if (rc != WALK_OK) {
        (*env)->ReleaseStringUTFChars(env, key, ckey);
        return -((jlong)rc);
    }
    {
        jlong id = adopt_walk(env, w, WALK_OK, ckey);
        (*env)->ReleaseStringUTFChars(env, key, ckey);
        return id;
    }
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_append(JNIEnv *env, jclass cls, jlong handle, jint type_code, jobject bag, jint len) {
    Walk *w = walk_handle_get((int)handle);
    void *raw;
    const char *name;
    int rc;
    (void)cls;
    if (w == NULL || bag == NULL || len < 0) return WALK_ENCODE;
    if (walk_jni_len((size_t)len) != WALK_OK) return WALK_ENCODE;
    raw = (*env)->GetDirectBufferAddress(env, bag);
    if (raw == NULL) return WALK_ENCODE;
    rc = walk_append_code(w, type_code, (const uint8_t *)raw, len);
    if (rc == WALK_OK) {
        name = walk_type_name(w, type_code);
        if (name != NULL) walk_place_note(w, name, (const uint8_t *)raw, len);
    }
    return rc;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_reserveSlot(JNIEnv *env, jclass cls, jlong handle, jint kind, jint link, jint cap) {
    Walk *w = walk_handle_get((int)handle);
    (void)env;
    (void)cls;
    if (w == NULL || cap < 0) return WALK_ENCODE;
    return walk_reserve_slot(w, kind, (uint32_t)link, (uint32_t)cap);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_reserveSegment(JNIEnv *env, jclass cls, jlong handle, jint segment_id) {
    Walk *w = walk_handle_get((int)handle);
    (void)env;
    (void)cls;
    if (w == NULL || segment_id < 0) return WALK_ENCODE;
    return walk_reserve_segment(w, (uint32_t)segment_id);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_updateSegment(JNIEnv *env, jclass cls, jlong handle, jint segment_id, jint entry, jdoubleArray packed) {
    Walk *w = walk_handle_get((int)handle);
    jdouble *fields;
    jsize n;
    int rc;
    (void)cls;
    if (w == NULL || packed == NULL || segment_id < 0) return WALK_ENCODE;
    n = (*env)->GetArrayLength(env, packed);
    if (n != SEG_PACKED) return WALK_ENCODE;
    fields = (*env)->GetDoubleArrayElements(env, packed, NULL);
    if (fields == NULL) return WALK_ENCODE;
    rc = walk_update_segment_packed(w, (uint32_t)segment_id, entry, fields, (int)n);
    (*env)->ReleaseDoubleArrayElements(env, packed, fields, JNI_ABORT);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_rangeBlankBytes(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return walk_range_blank_bytes();
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_segmentBytes(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return walk_segment_bytes();
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_backfillScanCalculated(
    JNIEnv *env, jclass cls, jlong handle, jint seq, jdoubleArray fields) {
    Walk *w = walk_handle_get((int)handle);
    jdouble raw[7];
    (void)cls;
    if (w == NULL || fields == NULL) return WALK_ENCODE;
    if ((*env)->GetArrayLength(env, fields) != 7) return WALK_ENCODE;
    (*env)->GetDoubleArrayRegion(env, fields, 0, 7, raw);
    return walk_scan_backfill_calculated(w, (int32_t)seq, raw, 7);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_backfillScanBssidRtt(
    JNIEnv *env, jclass cls, jlong handle, jint seq, jbyteArray mac,
    jint status, jdouble distance_m, jdouble stddev_m, jint attempts, jint successes, jint mc, jint az) {
    Walk *w = walk_handle_get((int)handle);
    jbyte raw[6];
    (void)cls;
    if (w == NULL || mac == NULL) return WALK_ENCODE;
    if ((*env)->GetArrayLength(env, mac) != 6) return WALK_ENCODE;
    (*env)->GetByteArrayRegion(env, mac, 0, 6, raw);
    return walk_scan_backfill_bssid_rtt(
        w, (int32_t)seq, (const uint8_t *)raw, (int)status, distance_m, stddev_m, (int)attempts, (int)successes, (int)mc, (int)az);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_backfillScanBssidUwb(
    JNIEnv *env, jclass cls, jlong handle, jint seq, jbyteArray mac, jdoubleArray fields) {
    Walk *w = walk_handle_get((int)handle);
    jbyte raw_mac[6];
    jdouble raw[6];
    (void)cls;
    if (w == NULL || mac == NULL || fields == NULL) return WALK_ENCODE;
    if ((*env)->GetArrayLength(env, mac) != 6 || (*env)->GetArrayLength(env, fields) != 6) return WALK_ENCODE;
    (*env)->GetByteArrayRegion(env, mac, 0, 6, raw_mac);
    (*env)->GetDoubleArrayRegion(env, fields, 0, 6, raw);
    return walk_scan_backfill_bssid_uwb(w, (int32_t)seq, (const uint8_t *)raw_mac, raw, 6);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_fillSlot(JNIEnv *env, jclass cls, jlong handle, jint kind, jint link, jobject bag, jint len, jint score) {
    Walk *w = walk_handle_get((int)handle);
    void *raw;
    (void)cls;
    if (w == NULL || bag == NULL || len < 0 || score <= 0) return WALK_ENCODE;
    if (walk_jni_len((size_t)len) != WALK_OK) return WALK_ENCODE;
    raw = (*env)->GetDirectBufferAddress(env, bag);
    if (raw == NULL) return WALK_ENCODE;
    return walk_fill_slot(w, kind, (uint32_t)link, (const uint8_t *)raw, len, (uint32_t)score);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_note(JNIEnv *env, jclass cls, jlong handle, jstring type, jobject bag, jint len) {
    Walk *w = walk_handle_get((int)handle);
    const char *name;
    void *raw;
    (void)cls;
    if (w == NULL || type == NULL || bag == NULL || len < 0) return;
    if (walk_jni_len((size_t)len) != WALK_OK) return;
    name = (*env)->GetStringUTFChars(env, type, NULL);
    raw = (*env)->GetDirectBufferAddress(env, bag);
    if (name != NULL && raw != NULL) walk_place_note(w, name, (const uint8_t *)raw, (int)len);
    if (name != NULL) (*env)->ReleaseStringUTFChars(env, type, name);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_records(JNIEnv *env, jclass cls, jlong handle) {
    uint8_t *p = NULL;
    int n = 0;
    Walk *w = walk_handle_get((int)handle);
    (void)cls;
    if (w == NULL || walk_records(w, &p, &n) != WALK_OK) return NULL;
    return bytes_of(env, p, n);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_pending(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return walk_pending(walk_handle_get((int)handle));
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_readFile(JNIEnv *env, jclass cls, jstring path) {
    const char *cpath;
    WalkRead *r = NULL;
    uint8_t *p = NULL;
    int n = 0;
    int rc;
    (void)cls;
    if (path == NULL) return NULL;
    cpath = (*env)->GetStringUTFChars(env, path, NULL);
    rc = walk_read_open(&r, cpath);
    (*env)->ReleaseStringUTFChars(env, path, cpath);
    if (rc != WALK_OK) return NULL;
    rc = walk_read_bags(r, &p, &n);
    walk_read_close(r);
    if (rc != WALK_OK) return NULL;
    return bytes_of(env, p, n);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_sync(JNIEnv *env, jclass cls, jlong handle, jint do_fsync) {
    (void)env;
    (void)cls;
    return walk_sync(walk_handle_get((int)handle), do_fsync);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_close(JNIEnv *env, jclass cls, jlong handle) {
    Walk *w = walk_handle_get((int)handle);
    (void)env;
    (void)cls;
    if (w == NULL) return;
    walk_place_unbind(w);
    walk_handle_release((int)handle);
    walk_close(w);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_solve(JNIEnv *env, jclass cls, jbyteArray bag) {
    jbyte *raw;
    jsize n;
    uint8_t *out = NULL;
    int out_n = 0;
    int rc;
    (void)cls;
    if (bag == NULL) return NULL;
    n = (*env)->GetArrayLength(env, bag);
    raw = (*env)->GetByteArrayElements(env, bag, NULL);
    rc = walk_place_solve((const uint8_t *)raw, (int)n, &out, &out_n);
    (*env)->ReleaseByteArrayElements(env, bag, raw, JNI_ABORT);
    if (rc != WALK_OK || out == NULL) {
        free(out);
        return NULL;
    }
    return bytes_of(env, out, out_n);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_solveFile(JNIEnv *env, jclass cls, jstring wm, jstring track, jbyteArray extra) {
    const char *cwm;
    const char *ctrack = NULL;
    jbyte *raw = NULL;
    jsize n = 0;
    uint8_t *out = NULL;
    int out_n = 0;
    int rc;
    (void)cls;
    if (wm == NULL) return NULL;
    cwm = (*env)->GetStringUTFChars(env, wm, NULL);
    if (track != NULL) ctrack = (*env)->GetStringUTFChars(env, track, NULL);
    if (extra != NULL) {
        n = (*env)->GetArrayLength(env, extra);
        raw = (*env)->GetByteArrayElements(env, extra, NULL);
    }
    rc = walk_place_solve_files(cwm, ctrack, raw == NULL ? NULL : (const uint8_t *)raw, (int)n, &out, &out_n);
    if (raw != NULL) (*env)->ReleaseByteArrayElements(env, extra, raw, JNI_ABORT);
    if (ctrack != NULL) (*env)->ReleaseStringUTFChars(env, track, ctrack);
    (*env)->ReleaseStringUTFChars(env, wm, cwm);
    if (rc != WALK_OK || out == NULL) {
        free(out);
        return NULL;
    }
    return bytes_of(env, out, out_n);
}

static jbyteArray solve_live_bytes(JNIEnv *env, const char *cwm, int fd, jbyteArray extra) {
    jbyte *raw = NULL;
    jsize n = 0;
    uint8_t *out = NULL;
    int out_n = 0;
    int rc;
    if (extra != NULL) {
        n = (*env)->GetArrayLength(env, extra);
        raw = (*env)->GetByteArrayElements(env, extra, NULL);
    }
    rc = walk_place_solve_live_fd(cwm, fd, raw == NULL ? NULL : (const uint8_t *)raw, (int)n, &out, &out_n);
    if (raw != NULL) (*env)->ReleaseByteArrayElements(env, extra, raw, JNI_ABORT);
    if (rc != WALK_OK || out == NULL) {
        free(out);
        return NULL;
    }
    return bytes_of(env, out, out_n);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_solveLive(JNIEnv *env, jclass cls, jstring wm, jbyteArray extra) {
    const char *cwm;
    jbyteArray out;
    (void)cls;
    if (wm == NULL) return NULL;
    cwm = (*env)->GetStringUTFChars(env, wm, NULL);
    out = solve_live_bytes(env, cwm, -1, extra);
    (*env)->ReleaseStringUTFChars(env, wm, cwm);
    return out;
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_solveLiveFd(JNIEnv *env, jclass cls, jint fd, jstring wm, jbyteArray extra) {
    const char *cwm = NULL;
    jbyteArray out;
    (void)cls;
    if (fd < 0) return NULL;
    if (wm != NULL) cwm = (*env)->GetStringUTFChars(env, wm, NULL);
    out = solve_live_bytes(env, cwm, fd, extra);
    if (cwm != NULL) (*env)->ReleaseStringUTFChars(env, wm, cwm);
    return out;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_dupFd(JNIEnv *env, jclass cls, jint fd) {
    (void)env;
    (void)cls;
    if (fd < 0) return -1;
    return dup(fd);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_openRead(JNIEnv *env, jclass cls, jstring path) {
    const char *cpath;
    int fd;
    (void)cls;
    if (path == NULL) return -1;
    cpath = (*env)->GetStringUTFChars(env, path, NULL);
    if (cpath == NULL) return -1;
    fd = open(cpath, O_RDONLY);
    (*env)->ReleaseStringUTFChars(env, path, cpath);
    return fd;
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_closeFd(JNIEnv *env, jclass cls, jint fd) {
    (void)env;
    (void)cls;
    if (fd >= 0) close(fd);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_parse(JNIEnv *env, jclass cls, jbyteArray file) {
    jbyte *raw;
    jsize n;
    uint8_t *p = NULL;
    int out_n = 0;
    int rc;
    (void)cls;
    if (file == NULL) return NULL;
    n = (*env)->GetArrayLength(env, file);
    raw = (*env)->GetByteArrayElements(env, file, NULL);
    rc = walk_parse((const uint8_t *)raw, (int)n, &p, &out_n);
    (*env)->ReleaseByteArrayElements(env, file, raw, JNI_ABORT);
    if (rc != WALK_OK) return NULL;
    return bytes_of(env, p, out_n);
}

JNIEXPORT jlong JNICALL Java_com_davidlang_walkformat_Engine_defaultReserve(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return (jlong)walk_default_reserve();
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_publishPosition(JNIEnv *env, jclass cls, jdoubleArray fields) {
    jsize n;
    jdouble tmp[16];
    (void)cls;
    if (fields == NULL) return;
    n = (*env)->GetArrayLength(env, fields);
    if (n > 16) n = 16;
    (*env)->GetDoubleArrayRegion(env, fields, 0, n, tmp);
    walk_pos_publish(tmp, (int)n);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_readPosition(JNIEnv *env, jclass cls, jdoubleArray fields) {
    jsize n;
    jdouble tmp[16];
    (void)cls;
    if (fields == NULL) return 0;
    n = (*env)->GetArrayLength(env, fields);
    if (n > 16) n = 16;
    if (!walk_pos_read(tmp, (int)n)) return 0;
    (*env)->SetDoubleArrayRegion(env, fields, 0, n, tmp);
    return 1;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_stopMean(
    JNIEnv *env, jclass cls, jdoubleArray packed, jint n, jint estimated, jdouble tau, jint min_fixes, jdoubleArray out) {
    StopFix *fixes = NULL;
    StopMean mean;
    jdouble *raw;
    jdouble o[12];
    int i;
    (void)cls;
    if (n < 0 || packed == NULL || out == NULL) return WALK_ENCODE;
    if ((*env)->GetArrayLength(env, packed) < n * 8 || (*env)->GetArrayLength(env, out) < 12) return WALK_ENCODE;
    if (n > 0) {
        fixes = (StopFix *)calloc((size_t)n, sizeof(StopFix));
        if (fixes == NULL) return WALK_IO;
    }
    raw = (*env)->GetDoubleArrayElements(env, packed, NULL);
    for (i = 0; i < n; i++) {
        int flags = (int)raw[i * 8 + 6];
        fixes[i].east = raw[i * 8];
        fixes[i].north = raw[i * 8 + 1];
        fixes[i].alt = raw[i * 8 + 2];
        fixes[i].sigma = raw[i * 8 + 3];
        fixes[i].v_sigma = raw[i * 8 + 4];
        fixes[i].time_ms = (int64_t)raw[i * 8 + 5];
        fixes[i].has_sigma = (flags & 1) != 0;
        fixes[i].has_alt = (flags & 2) != 0;
        fixes[i].has_v_sigma = (flags & 4) != 0;
        fixes[i].differential = (flags & 8) != 0;
    }
    (*env)->ReleaseDoubleArrayElements(env, packed, raw, JNI_ABORT);
    if (walk_stop_mean(fixes, n, estimated, tau, min_fixes, &mean) != WALK_OK) {
        free(fixes);
        return WALK_IO;
    }
    free(fixes);
    o[0] = mean.east;
    o[1] = mean.north;
    o[2] = mean.alt;
    o[3] = mean.accuracy;
    o[4] = mean.vertical_accuracy;
    o[5] = mean.n;
    o[6] = mean.n_eff;
    o[7] = mean.rho;
    o[8] = mean.span_s;
    o[9] = (double)mean.has_alt;
    o[10] = (double)mean.differential;
    o[11] = (double)mean.ok;
    (*env)->SetDoubleArrayRegion(env, out, 0, 12, o);
    return WALK_OK;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_rtcmHasBase(JNIEnv *env, jclass cls, jbyteArray rtcm) {
    jbyte *raw;
    int len;
    int rc;
    (void)cls;
    if (rtcm == NULL) return 0;
    len = (*env)->GetArrayLength(env, rtcm);
    raw = (*env)->GetByteArrayElements(env, rtcm, NULL);
    rc = walk_rtcm_has_base((const uint8_t *)raw, len);
    (*env)->ReleaseByteArrayElements(env, rtcm, raw, JNI_ABORT);
    return rc;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_solveDiff(
    JNIEnv *env, jclass cls, jbyteArray rtcm, jdoubleArray packed, jint n, jdouble age_ms, jdoubleArray out) {
    jbyte *bytes;
    jdouble *raw;
    double result[5];
    int has_seed;
    int has_h;
    int len;
    int rc;
    (void)cls;
    if (rtcm == NULL || packed == NULL || out == NULL || n < 0) return WALK_ENCODE;
    if ((*env)->GetArrayLength(env, packed) < 4 + n * 4 || (*env)->GetArrayLength(env, out) < 5) return WALK_ENCODE;
    len = (*env)->GetArrayLength(env, rtcm);
    bytes = (*env)->GetByteArrayElements(env, rtcm, NULL);
    raw = (*env)->GetDoubleArrayElements(env, packed, NULL);
    has_seed = ((int)raw[3] & 1) != 0;
    has_h = ((int)raw[3] & 2) != 0;
    rc = walk_solve_diff_bytes(
        (const uint8_t *)bytes, len, raw + 4, n, has_seed, raw[0], raw[1], has_h, raw[2], age_ms, result);
    (*env)->ReleaseDoubleArrayElements(env, packed, raw, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, rtcm, bytes, JNI_ABORT);
    if (rc != 0) return WALK_ENCODE;
    (*env)->SetDoubleArrayRegion(env, out, 0, 5, result);
    return WALK_OK;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_anchorMove(
    JNIEnv *env, jclass cls, jint old_rank, jint new_rank, jdouble old_accuracy, jdouble new_accuracy,
    jint venue_tie, jint new_grade, jint old_grade, jdouble moved_m, jdouble merge_m) {
    (void)env;
    (void)cls;
    return walk_anchor_move(old_rank, new_rank, old_accuracy, new_accuracy, venue_tie, new_grade, old_grade, moved_m, merge_m);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_offerAnchorPose(JNIEnv *env, jclass cls, jdoubleArray packed) {
    jdouble *raw;
    int n;
    (void)cls;
    if (packed == NULL) {
        walk_pos_anchor_clear();
        return;
    }
    n = (*env)->GetArrayLength(env, packed) / 4;
    if (n <= 0) {
        walk_pos_anchor_clear();
        return;
    }
    raw = (*env)->GetDoubleArrayElements(env, packed, NULL);
    walk_pos_anchor_offer(raw, n);
    (*env)->ReleaseDoubleArrayElements(env, packed, raw, JNI_ABORT);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_anchorOfferCount(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return walk_pos_anchor_count();
}

JNIEXPORT jlong JNICALL Java_com_davidlang_walkformat_Engine_refilterOpen(JNIEnv *env, jclass cls, jint count) {
    Refilter *r = NULL;
    (void)env;
    (void)cls;
    if (walk_refilter_open(&r, count) != WALK_OK) return 0;
    return (jlong)(intptr_t)r;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_refilterStep(JNIEnv *env, jclass cls, jlong handle, jint budget, jintArray out) {
    int generation = 0;
    int done = 0;
    jint pair[2];
    (void)cls;
    if (walk_refilter_step((Refilter *)(intptr_t)handle, budget, &generation, &done) != WALK_OK) return WALK_ENCODE;
    pair[0] = generation;
    pair[1] = done;
    if (out != NULL && (*env)->GetArrayLength(env, out) >= 2) (*env)->SetIntArrayRegion(env, out, 0, 2, pair);
    return WALK_OK;
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_setFakeMonoMs(JNIEnv *env, jclass cls, jlong mono_ms, jboolean enabled) {
    (void)env;
    (void)cls;
    wm_set_fake_mono_ms((uint64_t)mono_ms, enabled ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_refilterClose(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    walk_refilter_close((Refilter *)(intptr_t)handle);
}

JNIEXPORT jlong JNICALL Java_com_davidlang_walkformat_Engine_mapOpenFd(JNIEnv *env, jclass cls, jint fd) {
    WalkRead *r = NULL;
    int owned;
    (void)env;
    (void)cls;
    if (fd < 0) return 0;
    owned = dup(fd);
    if (owned < 0) return 0;
    if (walk_read_open_fd(&r, owned) != WALK_OK) r = NULL;
    return (jlong)(intptr_t)r;
}

JNIEXPORT jlong JNICALL Java_com_davidlang_walkformat_Engine_mapOpen(JNIEnv *env, jclass cls, jstring path) {
    const char *cpath;
    WalkRead *r = NULL;
    (void)cls;
    if (path == NULL) return 0;
    cpath = (*env)->GetStringUTFChars(env, path, NULL);
    if (walk_read_open(&r, cpath) != WALK_OK) r = NULL;
    (*env)->ReleaseStringUTFChars(env, path, cpath);
    return (jlong)(intptr_t)r;
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_mapIndex(JNIEnv *env, jclass cls, jlong handle) {
    uint8_t *out = NULL;
    int n = 0;
    (void)cls;
    if (walk_map_index((WalkRead *)(intptr_t)handle, &out, &n) != WALK_OK) return NULL;
    return bytes_of(env, out, n);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_mapScanCount(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return walk_map_scan_count((WalkRead *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_mapMaxSeq(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return walk_map_max_seq((WalkRead *)(intptr_t)handle);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_mapPoses(JNIEnv *env, jclass cls, jlong handle, jint limit) {
    uint8_t *out = NULL;
    int n = 0;
    (void)cls;
    if (walk_map_poses((WalkRead *)(intptr_t)handle, limit, &out, &n) != WALK_OK) return NULL;
    return bytes_of(env, out, n);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_livePoses(JNIEnv *env, jclass cls, jlong handle, jobject buffer, jint cap) {
    Walk *w = walk_handle_get((int)handle);
    void *addr;
    int n = 0;
    int rc;
    (void)cls;
    if (w == NULL || buffer == NULL || cap < 0) return -WALK_ENCODE;
    addr = (*env)->GetDirectBufferAddress(env, buffer);
    if (addr == NULL) return -WALK_ENCODE;
    rc = walk_live_poses_into(w, (uint8_t *)addr, cap, &n);
    if (rc == WALK_ENCODE) return n > 0 ? -n : -WALK_ENCODE;
    if (rc != WALK_OK) return -rc;
    return n;
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_mapClose(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    walk_read_close((WalkRead *)(intptr_t)handle);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_fastClear(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    walk_fast_clear();
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_fastHas(JNIEnv *env, jclass cls, jstring key) {
    const char *ckey;
    int found;
    (void)cls;
    if (key == NULL) return 0;
    ckey = (*env)->GetStringUTFChars(env, key, NULL);
    found = walk_fast_has(ckey);
    (*env)->ReleaseStringUTFChars(env, key, ckey);
    return found;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_fastTime(JNIEnv *env, jclass cls, jstring key, jlong time) {
    const char *ckey;
    int found;
    (void)cls;
    if (key == NULL) return 0;
    ckey = (*env)->GetStringUTFChars(env, key, NULL);
    found = walk_fast_time(ckey, (int64_t)time);
    (*env)->ReleaseStringUTFChars(env, key, ckey);
    return found;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_fastSeed(JNIEnv *env, jclass cls, jstring key, jdoubleArray points, jint n, jdoubleArray settings, jdouble yaw, jint gps_frame) {
    const char *ckey;
    jdouble *raw;
    jdouble setb[6];
    int seeded;
    (void)cls;
    if (key == NULL || settings == NULL || n < 0) return 0;
    if ((*env)->GetArrayLength(env, settings) < 6) return 0;
    if (n > 0 && (points == NULL || (*env)->GetArrayLength(env, points) < n * 7)) return 0;
    ckey = (*env)->GetStringUTFChars(env, key, NULL);
    (*env)->GetDoubleArrayRegion(env, settings, 0, 6, setb);
    raw = n > 0 ? (*env)->GetDoubleArrayElements(env, points, NULL) : NULL;
    seeded = walk_fast_seed(ckey, raw, n, setb, yaw, gps_frame);
    if (raw != NULL) (*env)->ReleaseDoubleArrayElements(env, points, raw, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, key, ckey);
    return seeded;
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_fastAdd(JNIEnv *env, jclass cls, jstring key, jdoubleArray point, jdoubleArray settings, jdouble yaw, jint gps_frame, jint ar_frame, jdoubleArray out) {
    const char *ckey;
    jdouble pt[7];
    jdouble setb[6];
    jdouble got[10];
    int rc;
    (void)cls;
    if (key == NULL || point == NULL || settings == NULL || out == NULL) return WALK_ENCODE;
    if ((*env)->GetArrayLength(env, point) < 7 || (*env)->GetArrayLength(env, settings) < 6 || (*env)->GetArrayLength(env, out) < 10) {
        return WALK_ENCODE;
    }
    ckey = (*env)->GetStringUTFChars(env, key, NULL);
    (*env)->GetDoubleArrayRegion(env, point, 0, 7, pt);
    (*env)->GetDoubleArrayRegion(env, settings, 0, 6, setb);
    rc = walk_fast_add(ckey, pt, setb, yaw, gps_frame, ar_frame, got);
    (*env)->ReleaseStringUTFChars(env, key, ckey);
    if (rc == WALK_OK) (*env)->SetDoubleArrayRegion(env, out, 0, 10, got);
    return rc;
}

static void unpack_tri_settings(const jdouble *s, TriSettings *out) {
    memset(out, 0, sizeof(*out));
    out->outlier_sigma = s[0];
    out->unknown_z_m = s[1];
    out->rtt_max_stddev_m = s[2];
    out->rtt_min_successes = (int)s[3];
    out->rtt_max_m = s[4];
    out->uwb_max_error_m = s[5];
    out->uwb_min_count = (int)s[6];
    out->uwb_off_axis_deg = s[7];
    out->uwb_angle_weight = s[8];
    out->uwb_module_offset_m = s[9];
    out->uwb_module_offset_sigma_m = s[10];
    out->uwb_phone_offset_m = s[11];
    out->uwb_phone_offset_sigma_m = s[12];
    out->rtt_offset_m = s[13];
    out->rtt_offset_sigma_m = s[14];
    out->phone_height_m = s[15];
    out->phone_height_sigma_m = s[16];
    out->tri_degen_err_m = s[17];
    out->uwb_angle_sigma_deg = s[18];
    out->rtt_noise_floor_m = s[19];
    out->uwb_phone_noise_floor_m = s[20];
    out->uwb_module_noise_floor_m = s[21];
    out->tri_drift_slope_sigma = s[22];
    out->tri_3d_min_ranges = (int)s[23];
    out->tri_3d_min_z_spread_m = s[24];
    out->tri_mirror_motion_max_m = s[25];
    out->field_ut_min = s[26];
    out->field_ut_max = s[27];
}

static void unpack_tri_ctx(const jdouble *c, TriContext *out) {
    memset(out, 0, sizeof(*out));
    out->has_venue_north = c[0] != 0.0;
    out->venue_north_deg = c[1];
    out->venue_north_sigma_deg = c[2];
    out->has_declination = c[3] != 0.0;
}

static void unpack_tri_sample(
    const char *id, int kind, const jint *iv, const jdouble *dv, TriSample *out) {
    memset(out, 0, sizeof(*out));
    if (id != NULL) strncpy(out->device_id, id, sizeof(out->device_id) - 1);
    out->kind = kind;
    out->moving = iv[0];
    out->has_anchor = iv[1];
    out->has_az = iv[2];
    out->has_sigma_v = iv[3];
    out->other_floor = iv[4];
    out->rtt_status = iv[5];
    out->rtt_attempts = iv[6];
    out->rtt_successes = iv[7];
    out->ebyte_qual = iv[8];
    out->ebyte_stale = iv[9];
    out->ebyte_buffered = iv[10];
    out->orient_is_true = iv[11];
    out->heading_is_true = iv[12];
    out->att_source = iv[13];

    out->t_s = dv[0];
    out->ax = dv[1];
    out->ay = dv[2];
    out->az = dv[3];
    out->sigma_h = dv[4];
    out->sigma_v = dv[5];
    out->distance_m = dv[6];
    out->stddev_m = dv[7];

    out->has_azimuth = isfinite(dv[8]);
    out->azimuth_deg = dv[8];
    out->has_azimuth_err = isfinite(dv[9]);
    out->azimuth_err_deg = dv[9];
    out->has_elevation = isfinite(dv[10]);
    out->elevation_deg = dv[10];
    out->has_elevation_err = isfinite(dv[11]);
    out->elevation_err_deg = dv[11];

    out->has_orient_q = isfinite(dv[12]) && isfinite(dv[13]) && isfinite(dv[14]) && isfinite(dv[15]);
    out->qx = dv[12];
    out->qy = dv[13];
    out->qz = dv[14];
    out->qw = dv[15];

    out->has_heading = isfinite(dv[16]);
    out->heading_rad = dv[16];
    out->has_heading_err = isfinite(dv[17]);
    out->heading_err_rad = dv[17];

    out->has_field_ut = isfinite(dv[18]);
    out->field_ut = dv[18];
}

static void unpack_tri_motion(const jdouble *m, TriMotionSnap *out) {
    memset(out, 0, sizeof(*out));
    out->has_ar = m[0] != 0.0;
    out->ar_tx = m[1];
    out->ar_ty = m[2];
    out->ar_tz = m[3];
    out->ar_cum_err = m[4];
    out->has_seg_dir = m[5] != 0.0;
    out->seg_dir_rad = m[6];
    out->seg_dir_err_rad = m[7];
    out->seg_dir_is_true = m[8] != 0.0;
    out->has_steps = m[9] != 0.0;
    out->steps_x = m[10];
    out->steps_y = m[11];
    out->steps_dx = m[12];
    out->steps_dy = m[13];
    out->steps_err = m[14];
    out->steps_dist_since_open = m[15];
    out->steps_is_true = m[16] != 0.0;
}

static void unpack_tri_gps_tie(const jdouble *g, TriGpsTie *out) {
    memset(out, 0, sizeof(*out));
    out->valid = g[0] != 0.0;
    out->x = g[1];
    out->y = g[2];
    out->fix_sigma_m = g[3];
    out->tie_center_x = g[4];
    out->tie_center_y = g[5];
    out->tie_row_sigma_m = g[6];
    out->tie_residual_m = g[7];
    out->north_sigma_deg = g[8];
}

static Val *v_i32(int32_t x) {
    Val *v = val_new(BAG_I32);
    if (v != NULL) v->i = x;
    return v;
}

static Val *v_f64(double x) {
    Val *v = val_new(BAG_F64);
    if (v != NULL) v->d = x;
    return v;
}

static Val *v_bool(int b) {
    Val *v = val_new(BAG_BOOL);
    if (v != NULL) v->i = b ? 1 : 0;
    return v;
}

static Val *v_str(const char *s) {
    Val *v = val_new(BAG_STR);
    if (v != NULL) {
        size_t n = s != NULL ? strlen(s) : 0;
        v->s = (char *)malloc(n + 1);
        if (v->s != NULL) {
            if (n > 0) memcpy(v->s, s, n);
            v->s[n] = 0;
        }
    }
    return v;
}

static int v_list_add(Val *list, Val *item) {
    Val **next;
    if (list == NULL || item == NULL) return -1;
    next = (Val **)realloc(list->kids, (size_t)(list->nkids + 1) * sizeof(Val *));
    if (next == NULL) return -1;
    list->kids = next;
    list->kids[list->nkids++] = item;
    return 0;
}

static Val *pack_tri_solution_val(
    const TriSolution *sol,
    int busy,
    const TriMirrorResolution *res,
    const int *backfilled,
    int n_res,
    int seg_updated) {
    Val *m = val_new(BAG_MAP);
    Val *drops = val_new(BAG_LIST);
    int i;
    if (m == NULL || drops == NULL) {
        val_free(m);
        val_free(drops);
        return NULL;
    }
    val_put(m, "solved", v_bool(sol->solved));
    val_put(m, "dim", v_i32(sol->dim));
    val_put(m, "used_direction", v_bool(sol->used_direction));
    val_put(m, "status_code", v_i32(sol->status_code));
    val_put(m, "busy", v_bool(busy));
    val_put(m, "n_combined", v_i32(sol->n_combined_ranges));
    val_put(m, "n_raw", v_i32(sol->n_raw_samples));
    val_put(m, "n_moving", v_i32(sol->n_moving_samples));
    val_put(m, "n_dropped", v_i32(sol->n_dropped_samples));
    if (sol->solved) {
        val_put(m, "x", v_f64(sol->x));
        val_put(m, "y", v_f64(sol->y));
        if (sol->has_z && isfinite(sol->z)) val_put(m, "z", v_f64(sol->z));
        val_put(m, "cov_xx", v_f64(sol->cov[0]));
        val_put(m, "cov_xy", v_f64(sol->cov[1]));
        val_put(m, "cov_xz", v_f64(sol->cov[2]));
        val_put(m, "cov_yy", v_f64(sol->cov[3]));
        val_put(m, "cov_yz", v_f64(sol->cov[4]));
        val_put(m, "cov_zz", v_f64(sol->cov[5]));
        val_put(m, "err_east", v_f64(sol->err_east));
        val_put(m, "err_north", v_f64(sol->err_north));
        if (sol->has_err_up && isfinite(sol->err_up)) val_put(m, "err_up", v_f64(sol->err_up));
        val_put(m, "err_horizontal", v_f64(sol->err_horizontal));
    }
    val_put(m, "mirror_present", v_bool(sol->mirror_present));
    if (sol->mirror_present) {
        val_put(m, "mirror_a_x", v_f64(sol->mirror_a_x));
        val_put(m, "mirror_a_y", v_f64(sol->mirror_a_y));
        val_put(m, "mirror_b_x", v_f64(sol->mirror_b_x));
        val_put(m, "mirror_b_y", v_f64(sol->mirror_b_y));
    }
    for (i = 0; i < sol->n_drops; i++) {
        Val *d = val_new(BAG_MAP);
        if (d == NULL) continue;
        val_put(d, "device", v_str(sol->drops[i].device));
        val_put(d, "kind", v_i32(sol->drops[i].kind));
        val_put(d, "reason", v_str(sol->drops[i].reason));
        val_put(d, "count", v_i32((int32_t)sol->drops[i].count));
        v_list_add(drops, d);
    }
    val_put(m, "drops", drops);

    if (res != NULL && n_res > 0) {
        Val *rlist = val_new(BAG_LIST);
        if (rlist != NULL) {
            for (i = 0; i < n_res; i++) {
                Val *rm = val_new(BAG_MAP);
                if (rm == NULL) continue;
                val_put(rm, "scan_seq", v_i32(res[i].scan_seq));
                val_put(rm, "winner", v_i32(res[i].winner));
                val_put(rm, "x", v_f64(res[i].x));
                val_put(rm, "y", v_f64(res[i].y));
                val_put(rm, "cov_xx", v_f64(res[i].cov[0]));
                val_put(rm, "cov_xy", v_f64(res[i].cov[1]));
                val_put(rm, "cov_yy", v_f64(res[i].cov[2]));
                val_put(rm, "err_east", v_f64(res[i].err_east));
                val_put(rm, "err_north", v_f64(res[i].err_north));
                val_put(rm, "err_horizontal", v_f64(res[i].err_horizontal));
                val_put(rm, "note", v_str(res[i].note));
                val_put(rm, "backfilled", v_bool(backfilled != NULL ? backfilled[i] : 0));
                v_list_add(rlist, rm);
            }
            val_put(m, "resolutions", rlist);
        }
    }
    val_put(m, "seg_updated", v_bool(seg_updated));
    val_put(m, "gps_outcome", v_i32(sol->gps_outcome));
    val_put(m, "gps_fused", v_bool(sol->gps_fused));
    if (sol->gps_outcome != TRI_GPS_NONE && isfinite(sol->gps_mahalanobis)) {
        val_put(m, "gps_mahalanobis", v_f64(sol->gps_mahalanobis));
        if (isfinite(sol->gps_outlier_sigma)) {
            val_put(m, "gps_outlier_sigma", v_f64(sol->gps_outlier_sigma));
        }
    }
    return m;
}

static jbyteArray val_to_jbytes(JNIEnv *env, Val *v) {
    Buf b;
    jbyteArray out;
    if (v == NULL) return NULL;
    buf_init(&b);
    if (val_to_bag(v, &b) != 0) {
        buf_free(&b);
        val_free(v);
        return NULL;
    }
    val_free(v);
    out = bytes_of(env, b.p, b.n);
    return out;
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_triResetSegment(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    walk_tri_worker_reset_segment();
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_triBeginWindow(
    JNIEnv *env, jclass cls, jdoubleArray settings, jdoubleArray ctx) {
    jdouble sb[28];
    jdouble cb[4];
    TriSettings ts;
    TriContext tc;
    (void)cls;
    if (settings == NULL || ctx == NULL) return;
    if ((*env)->GetArrayLength(env, settings) < 28 || (*env)->GetArrayLength(env, ctx) < 4) return;
    (*env)->GetDoubleArrayRegion(env, settings, 0, 28, sb);
    (*env)->GetDoubleArrayRegion(env, ctx, 0, 4, cb);
    unpack_tri_settings(sb, &ts);
    unpack_tri_ctx(cb, &tc);
    walk_tri_worker_begin_window(&ts, &tc);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_triSetContext(
    JNIEnv *env, jclass cls, jdoubleArray settings, jdoubleArray ctx) {
    jdouble sb[28];
    jdouble cb[4];
    TriSettings ts;
    TriContext tc;
    (void)cls;
    if (settings == NULL || ctx == NULL) return;
    if ((*env)->GetArrayLength(env, settings) < 28 || (*env)->GetArrayLength(env, ctx) < 4) return;
    (*env)->GetDoubleArrayRegion(env, settings, 0, 28, sb);
    (*env)->GetDoubleArrayRegion(env, ctx, 0, 4, cb);
    unpack_tri_settings(sb, &ts);
    unpack_tri_ctx(cb, &tc);
    walk_tri_worker_set_context(&ts, &tc);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_triAddSample(
    JNIEnv *env, jclass cls, jstring device_id, jint kind, jintArray ints, jdoubleArray doubles) {
    const char *cid;
    jint iv[14];
    jdouble dv[19];
    TriSample sp;
    (void)cls;
    if (device_id == NULL || ints == NULL || doubles == NULL) return;
    if ((*env)->GetArrayLength(env, ints) < 14 || (*env)->GetArrayLength(env, doubles) < 19) return;
    cid = (*env)->GetStringUTFChars(env, device_id, NULL);
    (*env)->GetIntArrayRegion(env, ints, 0, 14, iv);
    (*env)->GetDoubleArrayRegion(env, doubles, 0, 19, dv);
    unpack_tri_sample(cid, (int)kind, iv, dv, &sp);
    (*env)->ReleaseStringUTFChars(env, device_id, cid);
    walk_tri_worker_add_sample(&sp);
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_triGetRunning(JNIEnv *env, jclass cls) {
    TriSolution sol;
    int has_running;
    int busy;
    Val *v;
    (void)cls;
    has_running = walk_tri_worker_get_running(&sol);
    busy = walk_tri_worker_is_busy();
    if (!has_running && !busy) return NULL;
    v = pack_tri_solution_val(&sol, busy, NULL, NULL, 0, 0);
    return val_to_jbytes(env, v);
}

JNIEXPORT jint JNICALL Java_com_davidlang_walkformat_Engine_triIsBusy(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return walk_tri_worker_is_busy();
}

JNIEXPORT jbyteArray JNICALL Java_com_davidlang_walkformat_Engine_triCommit(
    JNIEnv *env, jclass cls,
    jlong walk_handle, jint segment_id, jint scan_seq, jdouble t_s,
    jint had_reserved_rtt,
    jobjectArray extra_rtt_ids, jintArray extra_rtt_ints, jdoubleArray extra_rtt_doubles,
    jdoubleArray motion, jdoubleArray gps_tie, jdouble fill_accuracy_m) {
    Walk *w = walk_handle > 0 ? walk_handle_get((int)walk_handle) : NULL;
    TriSample extra[TRI_MAX_SAMPLES];
    int n_extra = 0;
    TriMotionSnap ms;
    TriMotionSnap *ms_ptr = NULL;
    TriGpsTie gt;
    TriGpsTie *gt_ptr = NULL;
    TriSolution final_sol;
    TriMirrorResolution res[TRI_MAX_MIRRORS];
    int backfilled[TRI_MAX_MIRRORS];
    int n_res = 0;
    int seg_updated = 0;
    Val *v;
    (void)cls;

    if (motion != NULL && (*env)->GetArrayLength(env, motion) >= 17) {
        jdouble mb[17];
        (*env)->GetDoubleArrayRegion(env, motion, 0, 17, mb);
        unpack_tri_motion(mb, &ms);
        ms_ptr = &ms;
    }

    if (gps_tie != NULL && (*env)->GetArrayLength(env, gps_tie) >= 9) {
        jdouble gb[9];
        (*env)->GetDoubleArrayRegion(env, gps_tie, 0, 9, gb);
        unpack_tri_gps_tie(gb, &gt);
        if (gt.valid) gt_ptr = &gt;
    }

    if (extra_rtt_ids != NULL && extra_rtt_ints != NULL && extra_rtt_doubles != NULL) {
        int count = (int)(*env)->GetArrayLength(env, extra_rtt_ids);
        int ni = (int)(*env)->GetArrayLength(env, extra_rtt_ints);
        int nd = (int)(*env)->GetArrayLength(env, extra_rtt_doubles);
        if (count > TRI_MAX_SAMPLES) count = TRI_MAX_SAMPLES;
        if (count > 0 && ni >= count * 14 && nd >= count * 19) {
            jint *all_i = (*env)->GetIntArrayElements(env, extra_rtt_ints, NULL);
            jdouble *all_d = (*env)->GetDoubleArrayElements(env, extra_rtt_doubles, NULL);
            int i;
            if (all_i != NULL && all_d != NULL) {
                for (i = 0; i < count; i++) {
                    jstring js = (jstring)(*env)->GetObjectArrayElement(env, extra_rtt_ids, i);
                    const char *cid = js != NULL ? (*env)->GetStringUTFChars(env, js, NULL) : "";
                    unpack_tri_sample(cid, TRI_KIND_RTT, all_i + i * 14, all_d + i * 19, &extra[n_extra++]);
                    if (js != NULL) {
                        (*env)->ReleaseStringUTFChars(env, js, cid);
                        (*env)->DeleteLocalRef(env, js);
                    }
                }
            }
            if (all_i != NULL) (*env)->ReleaseIntArrayElements(env, extra_rtt_ints, all_i, JNI_ABORT);
            if (all_d != NULL) (*env)->ReleaseDoubleArrayElements(env, extra_rtt_doubles, all_d, JNI_ABORT);
        }
    }

    walk_tri_worker_commit_walk(
        w, extra, n_extra, (int)had_reserved_rtt,
        (int32_t)scan_seq, (int32_t)segment_id, t_s,
        ms_ptr, gt_ptr, fill_accuracy_m,
        &final_sol, res, backfilled, TRI_MAX_MIRRORS, &n_res, &seg_updated);

    v = pack_tri_solution_val(&final_sol, 0, res, backfilled, n_res, seg_updated);
    return val_to_jbytes(env, v);
}

JNIEXPORT void JNICALL Java_com_davidlang_walkformat_Engine_triStop(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    walk_tri_worker_stop();
}
