#define _GNU_SOURCE
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "tracee/pinned_elsewhere.h"

static pid_t tracer_of(pid_t tid)
{
	const char *field = "\nTracerPid:";
	char path[64];
	char status[4096];
	const char *found;
	ssize_t length;
	int fd;

	snprintf(path, sizeof(path), "/proc/%d/status", (int) tid);
	fd = open(path, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return 0;
	length = read(fd, status, sizeof(status) - 1);
	close(fd);
	if (length <= 0)
		return 0;
	status[length] = '\0';

	found = strstr(status, field);
	return found == NULL ? 0 : (pid_t) atoi(found + strlen(field));
}

bool pinned_elsewhere(pid_t tid, const cpu_set_t *answer)
{
	cpu_set_t tracer_set;
	pid_t tracer;

	if (CPU_COUNT(answer) != 1)
		return false;
	tracer = tracer_of(tid);
	if (tracer <= 0 || tracer == getpid())
		return false;
	return sched_getaffinity(tracer, sizeof(tracer_set), &tracer_set) == 0
		&& CPU_EQUAL(&tracer_set, answer);
}
