// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Takes the place of libmediandk.so for libVLC, to fix a deadlock of its hardware video decoder which freezes the
 * whole application. It mostly happens when the channel is changed.
 *
 * A thread of libVLC waits for the decoded pictures without any time limit. To close a channel, another thread
 * flushes the codec, which ends this wait, then waits for the first one to notice it. But when the flush comes just
 * before the first thread starts to wait for a picture, nothing ends its wait anymore. Both threads then wait for
 * each other, and the main thread waits for them.
 *
 * Here the wait for a picture also ends when no picture can come: when the codec has got nothing to decode since it
 * has been flushed. libVLC only starts to wait in this state if it's about to find out that there has been a flush,
 * and it ignores the errors of the codec in this case.
 *
 * See OutThread() and DecodeFlushLocked() in modules/codec/omxil/mediacodec.c. The name of the library is changed in
 * libVLC by application/app/build.gradle.kts.
 */
#include <dlfcn.h>
#include <pthread.h>
#include <stdbool.h>

#include <android/log.h>
#include <media/NdkMediaCodec.h>

#define EXPORT __attribute__((visibility("default")))
#define LOG(message) __android_log_write(ANDROID_LOG_INFO, "TvDecoder", message)

/* The state of the codec is checked with this period during the wait, in microseconds */
#define WAITING_STEP 100000

/* AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG, which isn't in the headers for the old versions of Android */
#define FLAG_CODEC_CONFIG 2

/* There is usually a single one */
#define MAX_CODECS 32

/* Codecs which have got something to decode since their last flush */
static AMediaCodec *fed_codecs[MAX_CODECS];
static bool is_full;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

static bool is_fed(const AMediaCodec *codec)
{
    pthread_mutex_lock(&lock);
    bool found = is_full;
    for (int i = 0; !found && i < MAX_CODECS; i++)
        found = fed_codecs[i] == codec;
    pthread_mutex_unlock(&lock);
    return found;
}

static void set_fed(AMediaCodec *codec, bool fed)
{
    int place = -1;
    pthread_mutex_lock(&lock);
    for (int i = 0; i < MAX_CODECS; i++)
    {
        if (fed_codecs[i] == codec)
        {
            place = i;
            break;
        }
        if (fed_codecs[i] == NULL && place < 0)
            place = i;
    }
    if (place >= 0)
        fed_codecs[place] = fed ? codec : NULL;
    else if (fed)
        /* Never supposed to happen. The waits have no limit then, as without this library */
        is_full = true;
    pthread_mutex_unlock(&lock);
}

/* --- Functions of the system library ------------------------------------------------------------------------- */

static void *library;

#define FUNCTION(result, name, parameters) static result (*system_##name) parameters;

#define FORWARD(result, name, parameters, arguments) \
    FUNCTION(result, name, parameters) \
    EXPORT result name parameters { return system_##name arguments; }

#define FORWARD_VOID(name, parameters, arguments) \
    FUNCTION(void, name, parameters) \
    EXPORT void name parameters { system_##name arguments; }

FORWARD(AMediaCodec *, AMediaCodec_createCodecByName, (const char *name), (name))
FORWARD(media_status_t, AMediaCodec_configure,
        (AMediaCodec *codec, const AMediaFormat *format, ANativeWindow *surface, AMediaCrypto *crypto, uint32_t flags),
        (codec, format, surface, crypto, flags))
FORWARD(media_status_t, AMediaCodec_start, (AMediaCodec *codec), (codec))
FORWARD(AMediaFormat *, AMediaCodec_getOutputFormat, (AMediaCodec *codec), (codec))
FORWARD(ssize_t, AMediaCodec_dequeueInputBuffer, (AMediaCodec *codec, int64_t timeout), (codec, timeout))
FORWARD(uint8_t *, AMediaCodec_getInputBuffer, (AMediaCodec *codec, size_t index, size_t *size), (codec, index, size))
FORWARD(uint8_t *, AMediaCodec_getOutputBuffer, (AMediaCodec *codec, size_t index, size_t *size), (codec, index, size))
FORWARD(media_status_t, AMediaCodec_releaseOutputBuffer, (AMediaCodec *codec, size_t index, bool render), (codec, index, render))
FORWARD(media_status_t, AMediaCodec_releaseOutputBufferAtTime,
        (AMediaCodec *codec, size_t index, int64_t timestamp), (codec, index, timestamp))
FORWARD(media_status_t, AMediaCodec_setOutputSurface, (AMediaCodec *codec, ANativeWindow *surface), (codec, surface))
FORWARD(AMediaFormat *, AMediaFormat_new, (void), ())
FORWARD(media_status_t, AMediaFormat_delete, (AMediaFormat *format), (format))
FORWARD_VOID(AMediaFormat_setString, (AMediaFormat *format, const char *name, const char *value), (format, name, value))
FORWARD_VOID(AMediaFormat_setInt32, (AMediaFormat *format, const char *name, int32_t value), (format, name, value))
FORWARD(bool, AMediaFormat_getInt32, (AMediaFormat *format, const char *name, int32_t *value), (format, name, value))

/* --- Functions which know if there is something to decode ----------------------------------------------------- */

FUNCTION(media_status_t, AMediaCodec_queueInputBuffer,
         (AMediaCodec *codec, size_t index, off_t offset, size_t size, uint64_t time, uint32_t flags))
EXPORT media_status_t AMediaCodec_queueInputBuffer(AMediaCodec *codec, size_t index, off_t offset, size_t size,
                                                   uint64_t time, uint32_t flags)
{
    /* The configuration of the codec doesn't give any picture */
    if (!(flags & FLAG_CODEC_CONFIG))
        set_fed(codec, true);
    return system_AMediaCodec_queueInputBuffer(codec, index, offset, size, time, flags);
}

FUNCTION(media_status_t, AMediaCodec_flush, (AMediaCodec *codec))
EXPORT media_status_t AMediaCodec_flush(AMediaCodec *codec)
{
    media_status_t status = system_AMediaCodec_flush(codec);
    set_fed(codec, false);
    return status;
}

FUNCTION(media_status_t, AMediaCodec_stop, (AMediaCodec *codec))
EXPORT media_status_t AMediaCodec_stop(AMediaCodec *codec)
{
    media_status_t status = system_AMediaCodec_stop(codec);
    set_fed(codec, false);
    return status;
}

FUNCTION(media_status_t, AMediaCodec_delete, (AMediaCodec *codec))
EXPORT media_status_t AMediaCodec_delete(AMediaCodec *codec)
{
    /* Another codec can be created at the same address */
    set_fed(codec, false);
    return system_AMediaCodec_delete(codec);
}

FUNCTION(ssize_t, AMediaCodec_dequeueOutputBuffer, (AMediaCodec *codec, AMediaCodecBufferInfo *info, int64_t timeout))
EXPORT ssize_t AMediaCodec_dequeueOutputBuffer(AMediaCodec *codec, AMediaCodecBufferInfo *info, int64_t timeout)
{
    if (timeout >= 0)
        return system_AMediaCodec_dequeueOutputBuffer(codec, info, timeout);
    for (;;)
    {
        ssize_t index = system_AMediaCodec_dequeueOutputBuffer(codec, info, WAITING_STEP);
        if (index != AMEDIACODEC_INFO_TRY_AGAIN_LATER)
            return index;
        if (!is_fed(codec))
        {
            LOG("Nothing to wait for after a flush");
            /* What the system answers to a wait ended by a flush */
            return AMEDIA_ERROR_UNKNOWN;
        }
    }
}

/*
 * Called when libVLC opens this library. The functions exist since Android 6, the oldest version of the application.
 * Without the system library this one can't be opened either, see Android.mk: libVLC then uses its other decoder
 */
__attribute__((constructor))
static void find_functions(void)
{
    LOG("Opened by libVLC");
    library = dlopen("libmediandk.so", RTLD_NOW);
    if (library == NULL)
        return;
#define FIND(name) *(void **) &system_##name = dlsym(library, #name)
    FIND(AMediaCodec_createCodecByName);
    FIND(AMediaCodec_configure);
    FIND(AMediaCodec_start);
    FIND(AMediaCodec_stop);
    FIND(AMediaCodec_flush);
    FIND(AMediaCodec_delete);
    FIND(AMediaCodec_getOutputFormat);
    FIND(AMediaCodec_dequeueInputBuffer);
    FIND(AMediaCodec_getInputBuffer);
    FIND(AMediaCodec_queueInputBuffer);
    FIND(AMediaCodec_dequeueOutputBuffer);
    FIND(AMediaCodec_getOutputBuffer);
    FIND(AMediaCodec_releaseOutputBuffer);
    FIND(AMediaCodec_releaseOutputBufferAtTime);
    FIND(AMediaCodec_setOutputSurface);
    FIND(AMediaFormat_new);
    FIND(AMediaFormat_delete);
    FIND(AMediaFormat_setString);
    FIND(AMediaFormat_setInt32);
    FIND(AMediaFormat_getInt32);
}
