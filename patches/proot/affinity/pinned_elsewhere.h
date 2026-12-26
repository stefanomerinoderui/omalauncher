#ifndef PINNED_ELSEWHERE_H
#define PINNED_ELSEWHERE_H

#include <sched.h>
#include <stdbool.h>
#include <sys/types.h>

bool pinned_elsewhere(pid_t tid, const cpu_set_t *answer);

#endif
