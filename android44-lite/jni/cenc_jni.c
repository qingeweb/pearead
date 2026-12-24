/*
 * Android 4.4 JNI bridge for the main-app CENC AES-CTR stream core.
 * Pure C, only libc/libdl — dlopen verified on JDRead (API 19).
 * Decrypts a full encrypted MP4 into a plain MP4 that MediaPlayer can play.
 */
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "sp_crypto.h"

static char g_last_error[192] = "";

typedef struct {
    FILE *fp;
    int64_t size;
} file_io;

static int64_t file_size(void *user) {
    return ((file_io *) user)->size;
}

static ptrdiff_t file_read_at(void *user, uint64_t offset, uint8_t *buffer, size_t length) {
    file_io *io = (file_io *) user;
    if (fseek(io->fp, (long) offset, SEEK_SET) != 0) return -1;
    return (ptrdiff_t) fread(buffer, 1, length, io->fp);
}

static void file_cancel(void *user) { (void) user; }

static void file_close(void *user) {
    file_io *io = (file_io *) user;
    if (io != NULL) {
        if (io->fp != NULL) fclose(io->fp);
        free(io);
    }
}

JNIEXPORT jint JNICALL
Java_com_pearead_lite_CencJni_nativeDecryptMp4(JNIEnv *env, jclass clazz,
                                         jstring j_in, jstring j_out,
                                         jbyteArray j_key) {
    (void) clazz;
    g_last_error[0] = 0;
    int rc = 0;
    const char *in_path = (*env)->GetStringUTFChars(env, j_in, NULL);
    const char *out_path = (*env)->GetStringUTFChars(env, j_out, NULL);
    if (in_path == NULL || out_path == NULL) {
        if (in_path) (*env)->ReleaseStringUTFChars(env, j_in, in_path);
        if (out_path) (*env)->ReleaseStringUTFChars(env, j_out, out_path);
        strcpy(g_last_error, "path allocation failed");
        return -3;
    }
    jsize key_len = (*env)->GetArrayLength(env, j_key);
    if (key_len != 16) {
        (*env)->ReleaseStringUTFChars(env, j_in, in_path);
        (*env)->ReleaseStringUTFChars(env, j_out, out_path);
        strcpy(g_last_error, "CENC key must be 16 bytes");
        return -5;
    }
    uint8_t key[16];
    (*env)->GetByteArrayRegion(env, j_key, 0, 16, (jbyte *) key);

    file_io *io = (file_io *) calloc(1, sizeof(file_io));
    io->fp = fopen(in_path, "rb");
    if (io->fp == NULL) {
        strcpy(g_last_error, "cannot open encrypted file");
        file_close(io);
        goto done;
    }
    if (fseek(io->fp, 0, SEEK_END) != 0) {
        strcpy(g_last_error, "cannot seek encrypted file");
        file_close(io);
        goto done;
    }
    long sz = ftell(io->fp);
    if (sz <= 0) {
        strcpy(g_last_error, "encrypted file is empty");
        file_close(io);
        goto done;
    }
    io->size = (int64_t) sz;
    sp_io spec;
    spec.user = io;
    spec.size = file_size;
    spec.read_at = file_read_at;
    spec.cancel = file_cancel;
    spec.close = file_close;

    sp_error err;
    memset(&err, 0, sizeof(err));
    sp_stream *stream = sp_stream_open(&spec, key, &err);
    if (stream == NULL) {
        snprintf(g_last_error, sizeof(g_last_error), "%s", err.message[0] ? err.message : "sp_stream_open failed");
        file_close(io);
        goto done;
    }

    FILE *out = fopen(out_path, "wb");
    if (out == NULL) {
        strcpy(g_last_error, "cannot create plain file");
        sp_stream_close(stream);
        goto done;
    }
    uint8_t *buf = (uint8_t *) malloc(65536);
    if (buf == NULL) {
        strcpy(g_last_error, "out of memory");
        fclose(out);
        sp_stream_close(stream);
        goto done;
    }
    for (;;) {
        ptrdiff_t n = sp_stream_read(stream, buf, 65536, &err);
        if (n < 0) {
            snprintf(g_last_error, sizeof(g_last_error), "%s", err.message[0] ? err.message : "decrypt failed");
            rc = err.code;
            break;
        }
        if (n == 0) break;
        if (fwrite(buf, 1, (size_t) n, out) != (size_t) n) {
            strcpy(g_last_error, "cannot write plain file");
            rc = -1;
            break;
        }
    }
    free(buf);
    fclose(out);
    sp_stream_close(stream);

done:
    (*env)->ReleaseStringUTFChars(env, j_in, in_path);
    (*env)->ReleaseStringUTFChars(env, j_out, out_path);
    return (jint) rc;
}

JNIEXPORT jstring JNICALL
Java_com_pearead_lite_CencJni_nativeLastError(JNIEnv *env, jclass clazz) {
    (void) clazz;
    return (*env)->NewStringUTF(env, g_last_error);
}
