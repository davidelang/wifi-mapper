#include "walk_engine.h"
#include "walk_place.h"
#include "wm_clock.h"

#include <fcntl.h>
#include <jni.h>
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
