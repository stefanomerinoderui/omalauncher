// SPDX-License-Identifier: MIT
#pragma once

#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define PANVK_IMPORT_CLEAR "PANVK_KBASE_IMPORT_CLEAR"
#define PANVK_IMPORT_SET "PANVK_KBASE_IMPORT_SET"
#define PANVK_CHANGES_NOTHING "0x000"
#define PANVK_SYSTEM_COHERENCY "0x400"
#define PANVK_LOCAL_COHERENCY "0x800"
#define PANVK_FLAG_DIGIT 2

static pthread_rwlock_t panvk_import_lock = PTHREAD_RWLOCK_INITIALIZER;
static char *panvk_import_clear;
static char *panvk_import_set;

static inline char *panvk_import_own_variable(const char *name) {
    size_t name_length = strlen(name);
    char *outlives_this_library = malloc(name_length + sizeof "=" PANVK_CHANGES_NOTHING);
    if (!outlives_this_library) return NULL;
    memcpy(outlives_this_library, name, name_length);
    memcpy(outlives_this_library + name_length, "=" PANVK_CHANGES_NOTHING, sizeof "=" PANVK_CHANGES_NOTHING);
    if (putenv(outlives_this_library) != 0) {
        free(outlives_this_library);
        return NULL;
    }
    return outlives_this_library + name_length + 1;
}

static inline void panvk_import_change(char *variable, const char *flag) {
    if (variable) variable[PANVK_FLAG_DIGIT] = flag[PANVK_FLAG_DIGIT];
}

static inline void panvk_import_prepare(void) {
    pthread_rwlock_wrlock(&panvk_import_lock);
    if (!panvk_import_clear) panvk_import_clear = panvk_import_own_variable(PANVK_IMPORT_CLEAR);
    if (!panvk_import_set) panvk_import_set = panvk_import_own_variable(PANVK_IMPORT_SET);
    pthread_rwlock_unlock(&panvk_import_lock);
}

static inline void panvk_import_begin_shared(void) {
    pthread_rwlock_wrlock(&panvk_import_lock);
    panvk_import_change(panvk_import_clear, PANVK_SYSTEM_COHERENCY);
    panvk_import_change(panvk_import_set, PANVK_LOCAL_COHERENCY);
}

static inline void panvk_import_end_shared(void) {
    panvk_import_change(panvk_import_clear, PANVK_CHANGES_NOTHING);
    panvk_import_change(panvk_import_set, PANVK_CHANGES_NOTHING);
    pthread_rwlock_unlock(&panvk_import_lock);
}

static inline void panvk_import_begin_own(void) { pthread_rwlock_rdlock(&panvk_import_lock); }

static inline void panvk_import_end_own(void) { pthread_rwlock_unlock(&panvk_import_lock); }
