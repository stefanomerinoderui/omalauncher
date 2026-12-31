#include <assert.h>
#include <stddef.h>

#include "fastpath_helpers.h"

int main(void) {
    int cloexec = -1;

    assert(fp_is_read_open_flags(0));
    assert(fp_is_read_open_flags(FP_O_CLOEXEC | FP_O_DIRECTORY | FP_O_NOFOLLOW));
    assert(!fp_is_read_open_flags(1));
    assert(!fp_is_read_open_flags(2));
    assert(!fp_is_read_open_flags(0100));
    assert(!fp_is_read_open_flags(01000000));

    assert(fp_read_fopen_cloexec("r", &cloexec) && cloexec == 0);
    assert(fp_read_fopen_cloexec("rb", &cloexec) && cloexec == 0);
    assert(fp_read_fopen_cloexec("re", &cloexec) && cloexec == 1);
    assert(fp_read_fopen_cloexec("rbe", &cloexec) && cloexec == 1);
    assert(fp_read_fopen_cloexec("reb", &cloexec) && cloexec == 1);
    assert(!fp_read_fopen_cloexec(NULL, &cloexec));
    assert(!fp_read_fopen_cloexec("", &cloexec));
    assert(!fp_read_fopen_cloexec("r+", &cloexec));
    assert(!fp_read_fopen_cloexec("w", &cloexec));
    assert(!fp_read_fopen_cloexec("rm", &cloexec));
    assert(!fp_read_fopen_cloexec("ree", &cloexec));
    assert(!fp_read_fopen_cloexec("rbb", &cloexec));

    struct fp_open_how how = {FP_O_CLOEXEC, 0, 0};
    assert(fp_openat2_kind(&how, sizeof how) == 1);
    how.resolve = FP_RESOLVE_IN_ROOT;
    assert(fp_openat2_kind(&how, sizeof how) == 2);
    how.resolve = 0x20;
    assert(fp_openat2_kind(&how, sizeof how) == 0);
    how.resolve = FP_RESOLVE_IN_ROOT;
    how.mode = 0644;
    assert(fp_openat2_kind(&how, sizeof how) == 0);
    how.mode = 0;
    how.flags = 1;
    assert(fp_openat2_kind(&how, sizeof how) == 0);
    how.flags = 0;
    assert(fp_openat2_kind(&how, sizeof how - 1) == 0);
    assert(fp_openat2_kind(NULL, sizeof how) == 0);
    return 0;
}
