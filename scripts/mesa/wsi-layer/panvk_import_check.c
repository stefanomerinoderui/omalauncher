// SPDX-License-Identifier: MIT
#include "panvk_import.h"

#include <stdatomic.h>
#include <stdio.h>

#define ROUNDS 20000
#define OWN_THREADS 4

static atomic_int failures;

static unsigned long flags_in(const char *name) {
    const char *value = getenv(name);
    return value ? strtoul(value, NULL, 0) : 0;
}

static void expect(const char *what, unsigned long cleared, unsigned long set) {
    unsigned long clears = flags_in(PANVK_IMPORT_CLEAR), sets = flags_in(PANVK_IMPORT_SET);
    if (clears == cleared && sets == set) return;
    if (atomic_fetch_add(&failures, 1) == 0) {
        printf("%s clears 0x%lx and sets 0x%lx instead of 0x%lx and 0x%lx\n", what, clears, sets, cleared, set);
    }
}

static void *allocate_own(void *unused) {
    for (int i = 0; i < ROUNDS; i++) {
        panvk_import_begin_own();
        expect("a program's own memory", 0, 0);
        panvk_import_end_own();
    }
    return unused;
}

static void *import_shared(void *unused) {
    for (int i = 0; i < ROUNDS; i++) {
        panvk_import_begin_shared();
        expect("a launcher's buffer", 0x400, 0x800);
        panvk_import_end_shared();
    }
    return unused;
}

int main(void) {
    setenv(PANVK_IMPORT_CLEAR, "0x400", 1);
    panvk_import_prepare();
    expect("a program started by an older launcher", 0, 0);
    panvk_import_prepare();

    pthread_t threads[OWN_THREADS + 1];
    for (int i = 0; i < OWN_THREADS; i++) pthread_create(&threads[i], NULL, allocate_own, NULL);
    pthread_create(&threads[OWN_THREADS], NULL, import_shared, NULL);
    for (int i = 0; i <= OWN_THREADS; i++) pthread_join(threads[i], NULL);

    expect("a program after its swapchain", 0, 0);
    return failures != 0;
}
