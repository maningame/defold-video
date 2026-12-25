#pragma once

#include <pthread.h>

namespace dmMutex
{
typedef pthread_mutex_t* HMutex;

inline HMutex New()
{
    HMutex mutex = new pthread_mutex_t;
    pthread_mutex_init(mutex, 0);
    return mutex;
}

struct Scoped
{
    HMutex mutex;
    Scoped(HMutex mutex) : mutex(mutex) { pthread_mutex_lock(mutex); }
    ~Scoped() { pthread_mutex_unlock(mutex); }
};
} // namespace dmMutex

#define DM_MUTEX_SCOPED_LOCK(mutex) dmMutex::Scoped scoped_lock(mutex)
