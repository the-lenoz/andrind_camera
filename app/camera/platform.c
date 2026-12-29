#include "util/thread.h"
#include "util/log.h"

#include <libavutil/log.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static enum sc_log_level threshold = SC_LOG_LEVEL_INFO;

void
sc_set_log_level(enum sc_log_level level) {
    threshold = level;
}

enum sc_log_level
sc_get_log_level(void) {
    return threshold;
}

void
sc_log(enum sc_log_level level, const char *fmt, ...) {
    if (level < threshold) {
        return;
    }
    va_list args;
    va_start(args, fmt);
    flockfile(stderr);
    vfprintf(stderr, fmt, args);
    fputc('\n', stderr);
    funlockfile(stderr);
    va_end(args);
}

void
sc_log_configure(void) {
    av_log_set_level(AV_LOG_WARNING);
    av_log_set_flags(av_log_get_flags() | AV_LOG_SKIP_REPEATED);
}

static void *
run_thread(void *data) {
    sc_thread *thread = data;
    thread->status = thread->fn(thread->data);
    return NULL;
}

bool
sc_thread_create(sc_thread *thread, sc_thread_fn fn, const char *name,
                 void *userdata) {
    thread->fn = fn;
    thread->data = userdata;
    int error = pthread_create(&thread->thread, NULL, run_thread, thread);
    if (error) {
        LOGE("Cannot start %s: %s", name, strerror(error));
        return false;
    }
    pthread_setname_np(thread->thread, name);
    return true;
}

void
sc_thread_join(sc_thread *thread, int *status) {
    pthread_join(thread->thread, NULL);
    if (status) {
        *status = thread->status;
    }
}

bool
sc_thread_set_priority(enum sc_thread_priority priority) {
    (void) priority;
    return false;
}

sc_thread_id
sc_thread_get_id(void) {
    return gettid();
}

bool
sc_thread_is_main(void) {
    return gettid() == getpid();
}

bool
sc_mutex_init(sc_mutex *mutex) {
#ifndef NDEBUG
    atomic_init(&mutex->locker, 0);
#endif
    return !pthread_mutex_init(&mutex->mutex, NULL);
}

void
sc_mutex_destroy(sc_mutex *mutex) {
    pthread_mutex_destroy(&mutex->mutex);
}

#ifndef NDEBUG
bool
sc_mutex_held(struct sc_mutex *mutex) {
    return atomic_load(&mutex->locker) == sc_thread_get_id();
}
#endif

void
sc_mutex_lock(sc_mutex *mutex) {
    assert(!sc_mutex_held(mutex));
    pthread_mutex_lock(&mutex->mutex);
#ifndef NDEBUG
    atomic_store(&mutex->locker, sc_thread_get_id());
#endif
}

void
sc_mutex_unlock(sc_mutex *mutex) {
    sc_mutex_assert(mutex);
#ifndef NDEBUG
    atomic_store(&mutex->locker, 0);
#endif
    pthread_mutex_unlock(&mutex->mutex);
}

bool
sc_cond_init(sc_cond *cond) {
    pthread_condattr_t attr;
    if (pthread_condattr_init(&attr)) {
        return false;
    }
    bool ok = !pthread_condattr_setclock(&attr, CLOCK_MONOTONIC)
           && !pthread_cond_init(&cond->cond, &attr);
    pthread_condattr_destroy(&attr);
    return ok;
}

void
sc_cond_destroy(sc_cond *cond) {
    pthread_cond_destroy(&cond->cond);
}

void
sc_cond_wait(sc_cond *cond, sc_mutex *mutex) {
    pthread_cond_wait(&cond->cond, &mutex->mutex);
#ifndef NDEBUG
    atomic_store(&mutex->locker, sc_thread_get_id());
#endif
}

bool
sc_cond_timedwait(sc_cond *cond, sc_mutex *mutex, sc_tick deadline) {
    struct timespec time = {
        .tv_sec = SC_TICK_TO_SEC(deadline),
        .tv_nsec = SC_TICK_TO_NS(deadline % SC_TICK_FREQ),
    };
    int result = pthread_cond_timedwait(&cond->cond, &mutex->mutex, &time);
#ifndef NDEBUG
    atomic_store(&mutex->locker, sc_thread_get_id());
#endif
    return !result;
}

void
sc_cond_signal(sc_cond *cond) {
    pthread_cond_signal(&cond->cond);
}

void
sc_cond_broadcast(sc_cond *cond) {
    pthread_cond_broadcast(&cond->cond);
}
