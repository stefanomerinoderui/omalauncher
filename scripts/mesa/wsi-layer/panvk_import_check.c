// SPDX-License-Identifier: MIT
#include "panvk_import.h"

#include <stdatomic.h>
#include <stdio.h>

#define ROUNDS 20000
#define OWN_THREADS 4

static atomic_int failures;

static void expect(const char *what, unsigned long wanted) {
    const char *value = getenv(PANVK_IMPORT_CLEAR);
    unsigned long mask = value ? strtoul(value, NULL, 0) : 0;
    if (mask == wanted) return;
    if (atomic_fetch_add(&failures, 1) == 0) printf("%s clears 0x%lx instead of 0x%lx\n", what, mask, wanted);
}

static void *allocate_own(void *unused) {
    for (int i = 0; i < ROUNDS; i++) {
        panvk_import_begin_own();
        expect("a program's own memory", 0);
        panvk_import_end_own();
    }
    return unused;
}

static void *import_shared(void *unused) {
    for (int i = 0; i < ROUNDS; i++) {
        panvk_import_begin_shared();
        expect("a launcher's buffer", 0x400);
        panvk_import_end_shared();
    }
    return unused;
}

int main(void) {
    setenv(PANVK_IMPORT_CLEAR, "0x400", 1);
    panvk_import_prepare();
    expect("a program started by an older launcher", 0);
    panvk_import_prepare();

    pthread_t threads[OWN_THREADS + 1];
    for (int i = 0; i < OWN_THREADS; i++) pthread_create(&threads[i], NULL, allocate_own, NULL);
    pthread_create(&threads[OWN_THREADS], NULL, import_shared, NULL);
    for (int i = 0; i <= OWN_THREADS; i++) pthread_join(threads[i], NULL);

    expect("a program after its swapchain", 0);
    return failures != 0;
}
