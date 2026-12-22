// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Test of decoder.c on a computer, see run.sh. The last part uses the codec from two threads as libVLC does, in the
 * same order and with the same variables: it's blocked forever after some time if the system library is used directly.
 */
#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

#include <media/NdkMediaCodec.h>

#define CHANGES 1000

static ssize_t (*dequeue)(AMediaCodec *, AMediaCodecBufferInfo *, int64_t);
static media_status_t (*queue)(AMediaCodec *, size_t, off_t, size_t, uint64_t, uint32_t);
static media_status_t (*flush)(AMediaCodec *);
static AMediaCodec *const codec = (AMediaCodec *) 0x1000;
static AMediaCodecBufferInfo info;
static int *messages;
static int failures;

static double seconds(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

static void check(const char *name, bool ok)
{
    printf("%s %s\n", ok ? "ok   " : "FAIL ", name);
    failures += !ok;
}

static void *flush_later(void *data)
{
    (void) data;
    usleep(150000);
    flush(codec);
    return NULL;
}

/* --- The threads of libVLC ----------------------------------------------------------------------------------- */

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t cond = PTHREAD_COND_INITIALIZER, dec_cond = PTHREAD_COND_INITIALIZER;
static bool b_flush_out, b_output_ready, b_aborted, finished;

/* Makes the thread be interrupted at the worst time, as on a busy device */
static unsigned pause_seed = 1;
static void pause_sometimes(void)
{
    if (rand_r(&pause_seed) % 4 == 0)
        usleep(300);
}

static void *out_thread(void *data)
{
    (void) data;
    pthread_mutex_lock(&lock);
    while (!finished)
    {
        while (!b_flush_out && !b_output_ready && !finished)
            pthread_cond_wait(&cond, &lock);
        if (b_flush_out)
        {
            b_flush_out = false;
            pthread_cond_broadcast(&dec_cond);
            continue;
        }
        if (finished)
            break;
        pthread_mutex_unlock(&lock);
        pause_sometimes();
        ssize_t index = dequeue(codec, &info, -1);
        pthread_mutex_lock(&lock);
        if (b_flush_out)
            continue;
        if (index < 0)
        {
            /* libVLC gives up decoding */
            b_aborted = true;
            pthread_cond_broadcast(&dec_cond);
            break;
        }
    }
    pthread_mutex_unlock(&lock);
    return NULL;
}

static void change_channels(int count)
{
    int before = *messages;
    pthread_t thread;
    pthread_create(&thread, NULL, out_thread, NULL);
    unsigned seed = 2;
    int i;
    for (i = 0; i < count && !b_aborted; i++)
    {
        pthread_mutex_lock(&lock);
        queue(codec, 0, 0, 10, 0, 2);
        queue(codec, 0, 0, 10, 0, 0);
        b_output_ready = true;
        pthread_cond_broadcast(&cond);
        pthread_mutex_unlock(&lock);
        usleep(rand_r(&seed) % 400);

        pthread_mutex_lock(&lock);
        b_flush_out = true;
        b_output_ready = false;
        flush(codec);
        pthread_cond_broadcast(&cond);
        double start = seconds();
        while (!b_aborted && b_flush_out && seconds() - start < 5)
        {
            struct timespec t;
            clock_gettime(CLOCK_REALTIME, &t);
            t.tv_sec += 1;
            pthread_cond_timedwait(&dec_cond, &lock, &t);
        }
        bool is_blocked = b_flush_out && !b_aborted;
        pthread_mutex_unlock(&lock);
        if (is_blocked)
        {
            printf("blocked after %d changes\n", i + 1);
            check("the threads never wait for each other", false);
            exit(1);
        }
    }
    printf("%d changes, %d times a flush came just before a wait\n", i, *messages - before);
    check("the threads never wait for each other", i == count);
    check("libVLC never gives up decoding", !b_aborted);
    pthread_mutex_lock(&lock);
    finished = true;
    pthread_cond_broadcast(&cond);
    pthread_mutex_unlock(&lock);
    pthread_join(thread, NULL);
}

int main(int count, char **arguments)
{
    setvbuf(stdout, NULL, _IOLBF, 0);
    void *library = dlopen(arguments[1], RTLD_NOW);
    if (library == NULL)
    {
        printf("FAIL  %s\n", dlerror());
        return 1;
    }
    *(void **) &dequeue = dlsym(library, "AMediaCodec_dequeueOutputBuffer");
    *(void **) &queue = dlsym(library, "AMediaCodec_queueInputBuffer");
    *(void **) &flush = dlsym(library, "AMediaCodec_flush");
    messages = dlsym(library, "logged_messages");
    int32_t (*get)(AMediaFormat *, const char *, int32_t *);
    *(void **) &get = dlsym(library, "AMediaFormat_getInt32");
    int32_t value = 0;
    check("the other functions are the ones of the system", get(NULL, "width", &value) && value == 42);

    if (count > 2)
    {
        /* The first tests would already have no end */
        change_channels(CHANGES);
        return failures != 0;
    }

    double start = seconds();
    check("a wait with a limit isn't changed", dequeue(codec, &info, 50000) == AMEDIACODEC_INFO_TRY_AGAIN_LATER && seconds() - start < 0.09);

    queue(codec, 0, 0, 10, 0, 0);
    start = seconds();
    check("a picture ends the wait, even after some time", dequeue(codec, &info, -1) == 5 && seconds() - start > 0.3);

    pthread_t thread;
    queue(codec, 0, 0, 10, 0, 0);
    pthread_create(&thread, NULL, flush_later, NULL);
    start = seconds();
    check("a flush ends the wait", dequeue(codec, &info, -1) < AMEDIACODEC_INFO_TRY_AGAIN_LATER && seconds() - start < 0.2);
    pthread_join(thread, NULL);

    start = seconds();
    queue(codec, 0, 0, 10, 0, 0);
    flush(codec);
    alarm(10);
    check("a flush just before the wait ends it too", dequeue(codec, &info, -1) < AMEDIACODEC_INFO_TRY_AGAIN_LATER && seconds() - start < 0.3);
    queue(codec, 0, 0, 10, 0, 2);
    check("the configuration of the codec isn't something to decode", dequeue(codec, &info, -1) < AMEDIACODEC_INFO_TRY_AGAIN_LATER);
    alarm(0);

    change_channels(CHANGES);
    printf("RESULT %s\n", failures == 0 ? "ok" : "failed");
    return failures != 0;
}
