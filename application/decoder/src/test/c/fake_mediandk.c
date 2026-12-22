// SPDX-License-Identifier: GPL-2.0-or-later
// A libmediandk.so which gives a picture some time after having got something to decode, unless it's flushed before
#include <pthread.h>
#include <time.h>

#include <android/log.h>
#include <media/NdkMediaCodec.h>

#define DECODING_TIME 350000 /* microseconds */

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed = PTHREAD_COND_INITIALIZER;
static int64_t ready_at; /* 0 without anything to decode */
static int flushes;

static int64_t now(void)
{
    struct timespec t;
    clock_gettime(CLOCK_REALTIME, &t);
    return t.tv_sec * INT64_C(1000000) + t.tv_nsec / 1000;
}

media_status_t AMediaCodec_queueInputBuffer(AMediaCodec *codec, size_t index, off_t offset, size_t size, uint64_t time, uint32_t flags)
{
    (void) codec; (void) index; (void) offset; (void) size; (void) time;
    pthread_mutex_lock(&lock);
    if (!(flags & 2))
        ready_at = now() + DECODING_TIME;
    pthread_mutex_unlock(&lock);
    return AMEDIA_OK;
}

media_status_t AMediaCodec_flush(AMediaCodec *codec)
{
    (void) codec;
    pthread_mutex_lock(&lock);
    ready_at = 0;
    flushes++;
    pthread_cond_broadcast(&changed);
    pthread_mutex_unlock(&lock);
    return AMEDIA_OK;
}

ssize_t AMediaCodec_dequeueOutputBuffer(AMediaCodec *codec, AMediaCodecBufferInfo *info, int64_t timeout)
{
    (void) codec; (void) info;
    int64_t end = timeout < 0 ? INT64_MAX : now() + timeout;
    ssize_t index = AMEDIACODEC_INFO_TRY_AGAIN_LATER;
    pthread_mutex_lock(&lock);
    int before = flushes;
    while (now() < end)
    {
        if (flushes != before)
        {
            index = AMEDIA_ERROR_UNKNOWN;
            break;
        }
        if (ready_at != 0 && now() >= ready_at)
        {
            ready_at = 0;
            index = 5;
            break;
        }
        int64_t until = now() + 5000;
        struct timespec t = { until / 1000000, until % 1000000 * 1000 };
        pthread_cond_timedwait(&changed, &lock, &t);
    }
    pthread_mutex_unlock(&lock);
    return index;
}

int logged_messages;
int __android_log_write(int priority, const char *tag, const char *message)
{
    (void) priority; (void) tag; (void) message;
    return ++logged_messages;
}

media_status_t AMediaCodec_stop(AMediaCodec *codec) { return AMediaCodec_flush(codec); }
media_status_t AMediaCodec_delete(AMediaCodec *codec) { (void) codec; return AMEDIA_OK; }
int32_t AMediaFormat_getInt32(AMediaFormat *format, const char *name, int32_t *value)
{
    (void) format; (void) name;
    *value = 42;
    return true;
}
