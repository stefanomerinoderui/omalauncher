#ifndef EVDEV_HOOK_H
#define EVDEV_HOOK_H

#include <stdbool.h>

#include "tracee/tracee.h"
#include "tracee/reg.h"

#define EVIOC_TYPE 'E'

bool evdev_redirect_open(Tracee *tracee, const char *guest_path, Reg reg);

bool evdev_handle_ioctl(Tracee *tracee);

#endif
