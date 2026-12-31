#ifndef FASTPATH_HELPERS_H
#define FASTPATH_HELPERS_H

#define FP_O_ACCMODE 03
#define FP_O_NOCTTY 0400
#define FP_O_NONBLOCK 04000
#define FP_O_DIRECTORY 040000
#define FP_O_NOFOLLOW 0100000
#define FP_O_LARGEFILE 0400000
#define FP_O_CLOEXEC 02000000
#define FP_O_PATH 010000000
#define FP_READ_OPEN_FLAGS (FP_O_CLOEXEC | FP_O_NOCTTY | FP_O_NONBLOCK | FP_O_DIRECTORY | FP_O_NOFOLLOW | FP_O_LARGEFILE | FP_O_PATH)
#define FP_RESOLVE_IN_ROOT 0x10

struct fp_open_how {
    unsigned long flags;
    unsigned long mode;
    unsigned long resolve;
};

static inline int fp_is_read_open_flags(unsigned long flags) {
    return !(flags & FP_O_ACCMODE) && !(flags & ~(unsigned long)FP_READ_OPEN_FLAGS);
}

static inline int fp_read_fopen_cloexec(const char *mode, int *cloexec) {
    if (!mode || mode[0] != 'r') return 0;
    int e = 0, b = 0;
    for (const char *p = mode + 1; *p; p++) {
        if (*p == 'e' && !e) e = 1;
        else if (*p == 'b' && !b) b = 1;
        else return 0;
    }
    *cloexec = e;
    return 1;
}

static inline int fp_openat2_kind(const struct fp_open_how *how, unsigned long size) {
    if (!how || size != sizeof(struct fp_open_how) || how->mode != 0) return 0;
    if (!fp_is_read_open_flags(how->flags)) return 0;
    if (how->resolve == 0) return 1;
    if (how->resolve == FP_RESOLVE_IN_ROOT) return 2;
    return 0;
}

#endif
