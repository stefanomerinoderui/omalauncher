#ifndef FOREIGN_RUNNER_H
#define FOREIGN_RUNNER_H

#include <limits.h>

#include "tracee/tracee.h"

int foreign_runner_expand(Tracee *tracee, char host_path[PATH_MAX], char user_path[PATH_MAX]);

#endif
