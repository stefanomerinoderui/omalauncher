#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/input.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "cli/note.h"
#include "syscall/evdev.h"
#include "syscall/evdev_hook.h"
#include "syscall/syscall.h"
#include "syscall/sysnum.h"
#include "tracee/mem.h"
#include "tracee/reg.h"
#include "tracee/tracee.h"

#define EVDEV_PLACEHOLDER "/dev/input/event0"
#define EVIOC_TYPE 'E'
#define EVIOC_MAX_SIZE 16384

static bool is_event_path(const char *path) {
    return strcmp(path, EVDEV_PLACEHOLDER) == 0;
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

static void send_rumble(const struct evdev_rumble *rumble) {
    const char *streams = getenv("PROOT_EVDEV_STREAMS");
    char path[PATH_MAX];

    int length = snprintf(path, sizeof path, "%s.rumble", streams);
    if (length < 0 || (size_t)length >= sizeof path) return;
    int fd = open(path, O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return;
    if (write(fd, rumble, sizeof *rumble) < 0) note(NULL, WARNING, SYSTEM, "can't send rumble");
    close(fd);
}

static long upload_effect(Tracee *tracee, word_t arg) {
    uint8_t effect[RUMBLE_EFFECT_SIZE];
    struct evdev_rumble rumble;

    if (read_data(tracee, effect, arg, sizeof effect) < 0) return -EFAULT;
    long result = evdev_upload(effect, &rumble);
    if (result < 0) return result;
    if (write_data(tracee, arg, effect, sizeof effect) < 0) return -EFAULT;
    send_rumble(&rumble);
    return 0;
}

static long remove_effect(word_t effect) {
    const struct evdev_rumble stop = {.effect = (uint16_t)effect};
    send_rumble(&stop);
    return 0;
}

static long answer(Tracee *tracee, word_t cmd, word_t arg) {
    uint8_t buffer[EVIOC_MAX_SIZE];
    size_t written = 0;
    size_t capacity = _IOC_SIZE(cmd);

    if (_IOC_NR(cmd) == _IOC_NR(EVIOCSFF)) return upload_effect(tracee, arg);
    if (_IOC_NR(cmd) == _IOC_NR(EVIOCRMFF)) return remove_effect(arg);
    if (capacity > sizeof buffer) capacity = sizeof buffer;
    long result = evdev_answer(cmd, buffer, capacity, &written);
    if (written > 0 && write_data(tracee, arg, buffer, written) < 0) return -EFAULT;
    return result;
}

bool evdev_handle_ioctl(Tracee *tracee) {
    const word_t cmd = peek_reg(tracee, CURRENT, SYSARG_2);
    const word_t arg = peek_reg(tracee, CURRENT, SYSARG_3);

    if (_IOC_TYPE(cmd) != EVIOC_TYPE || !is_stream(tracee, (int)peek_reg(tracee, CURRENT, SYSARG_1))) return false;
    poke_reg(tracee, SYSARG_RESULT, (word_t)answer(tracee, cmd, arg));
    set_sysnum(tracee, PR_void);
    return true;
}
