#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/ioctl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "syscall/evdev.h"
#include "syscall/evdev_hook.h"
#include "syscall/syscall.h"
#include "syscall/sysnum.h"
#include "tracee/mem.h"
#include "tracee/reg.h"
#include "tracee/tracee.h"

#define EVDEV_PREFIX "/dev/input/event"
#define EVIOC_TYPE 'E'
#define EVIOC_MAX_SIZE 16384

static bool is_event_path(const char *path) {
    if (strncmp(path, EVDEV_PREFIX, sizeof EVDEV_PREFIX - 1) != 0) return false;
    const char *digits = path + sizeof EVDEV_PREFIX - 1;
    if (*digits == '\0') return false;
    for (; *digits != '\0'; digits++)
        if (*digits < '0' || *digits > '9') return false;
    return true;
}

bool evdev_redirect_open(Tracee *tracee, const char *guest_path, Reg reg) {
    static unsigned sequence;
    const char *streams = getenv("PROOT_EVDEV_STREAMS");
    char stream[PATH_MAX];

    if (streams == NULL || !is_event_path(guest_path)) return false;
    int length = snprintf(stream, sizeof stream, "%s/%s.%d.%u", streams, guest_path + sizeof "/dev/input/" - 1, (int)tracee->pid, sequence++);
    if (length < 0 || (size_t)length >= sizeof stream) return false;
    if (mkfifo(stream, 0600) < 0) return false;
    return set_sysarg_path(tracee, stream, reg) >= 0;
}

static bool is_stream(const Tracee *tracee, int fd) {
    const char *streams = getenv("PROOT_EVDEV_STREAMS");
    char link[64];
    char target[PATH_MAX];

    if (streams == NULL) return false;
    snprintf(link, sizeof link, "/proc/%d/fd/%d", (int)tracee->pid, fd);
    ssize_t length = readlink(link, target, sizeof target - 1);
    if (length <= 0) return false;
    target[length] = '\0';
    size_t prefix = strlen(streams);
    return strncmp(target, streams, prefix) == 0 && target[prefix] == '/';
}

bool evdev_handle_ioctl(Tracee *tracee) {
    const word_t cmd = peek_reg(tracee, CURRENT, SYSARG_2);
    const word_t arg = peek_reg(tracee, CURRENT, SYSARG_3);
    uint8_t buffer[EVIOC_MAX_SIZE];
    size_t written = 0;

    if (_IOC_TYPE(cmd) != EVIOC_TYPE || !is_stream(tracee, (int)peek_reg(tracee, CURRENT, SYSARG_1))) return false;
    size_t capacity = _IOC_SIZE(cmd);
    if (capacity > sizeof buffer) capacity = sizeof buffer;
    long result = evdev_answer(cmd, buffer, capacity, &written);
    if (written > 0 && write_data(tracee, arg, buffer, written) < 0) result = -EFAULT;
    poke_reg(tracee, SYSARG_RESULT, (word_t)result);
    set_sysnum(tracee, PR_void);
    return true;
}
