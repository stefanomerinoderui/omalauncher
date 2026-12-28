// SPDX-License-Identifier: MIT
#pragma once

#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define PANVK_IMPORT_CLEAR "PANVK_KBASE_IMPORT_CLEAR"
#define PANVK_CLEARS_NOTHING "0x000"
#define PANVK_CLEARS_SYSTEM_COHERENCY "0x400"
#define PANVK_CLEAR_DIGIT 2

static pthread_rwlock_t panvk_import_lock = PTHREAD_RWLOCK_INITIALIZER;
static char *panvk_import_clear;

static inline void panvk_import_prepare(void) {
    pthread_rwlock_wrlock(&panvk_import_lock);
    if (!panvk_import_clear) {
        char *outlives_this_library = strdup(PANVK_IMPORT_CLEAR "=" PANVK_CLEARS_NOTHING);
        if (outlives_this_library && putenv(outlives_this_library) == 0) {
            panvk_import_clear = outlives_this_library + sizeof PANVK_IMPORT_CLEAR;
        }
    }
    pthread_rwlock_unlock(&panvk_import_lock);
}

static inline void panvk_import_begin_shared(void) {
    pthread_rwlock_wrlock(&panvk_import_lock);
    if (panvk_import_clear) panvk_import_clear[PANVK_CLEAR_DIGIT] = PANVK_CLEARS_SYSTEM_COHERENCY[PANVK_CLEAR_DIGIT];
}

static inline void panvk_import_end_shared(void) {
    if (panvk_import_clear) panvk_import_clear[PANVK_CLEAR_DIGIT] = PANVK_CLEARS_NOTHING[PANVK_CLEAR_DIGIT];
    pthread_rwlock_unlock(&panvk_import_lock);
}

static inline void panvk_import_begin_own(void) { pthread_rwlock_rdlock(&panvk_import_lock); }

static inline void panvk_import_end_own(void) { pthread_rwlock_unlock(&panvk_import_lock); }
