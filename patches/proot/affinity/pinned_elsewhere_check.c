#define _GNU_SOURCE
#include <assert.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/ptrace.h>
#include <sys/wait.h>
#include <unistd.h>

#include "tracee/pinned_elsewhere.h"

#define CANNOT_TRACE 77
#define EVERY_CPU -1

static cpu_set_t available;

static cpu_set_t only(int cpu)
{
	cpu_set_t set;

	if (cpu == EVERY_CPU)
		return available;
	CPU_ZERO(&set);
	CPU_SET(cpu, &set);
	return set;
}

static void keep_on(pid_t pid, int cpu)
{
	cpu_set_t set = only(cpu);

	assert(sched_setaffinity(pid, sizeof(set), &set) == 0);
}

static pid_t sleeper(int cpu)
{
	pid_t pid = fork();

	assert(pid >= 0);
	if (pid == 0) {
		for (;;)
			pause();
	}
	keep_on(pid, cpu);
	return pid;
}

struct pair {
	pid_t tracer;
	pid_t child;
};

static struct pair traced(int tracer_cpu, int child_cpu)
{
	struct pair pair;
	int report[2];

	assert(pipe(report) == 0);
	pair.tracer = fork();
	assert(pair.tracer >= 0);
	if (pair.tracer == 0) {
		int status;
		pid_t child = fork();

		if (child == 0) {
			if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) != 0)
				_exit(CANNOT_TRACE);
			raise(SIGSTOP);
			for (;;)
				pause();
		}
		if (child < 0 || waitpid(child, &status, 0) != child || !WIFSTOPPED(status))
			child = 0;
		else {
			keep_on(child, child_cpu);
			keep_on(0, tracer_cpu);
		}
		if (write(report[1], &child, sizeof(child)) != sizeof(child))
			_exit(1);
		for (;;)
			pause();
	}
	close(report[1]);
	assert(read(report[0], &pair.child, sizeof(pair.child)) == sizeof(pair.child));
	close(report[0]);
	if (pair.child == 0) {
		kill(pair.tracer, SIGKILL);
		exit(CANNOT_TRACE);
	}
	return pair;
}

static void end(struct pair pair)
{
	kill(pair.child, SIGKILL);
	kill(pair.tracer, SIGKILL);
	assert(waitpid(pair.tracer, NULL, 0) == pair.tracer);
}

int main(void)
{
	int first = -1, second = -1;
	cpu_set_t answer;
	struct pair pair;
	pid_t pid;
	int cpu, status;

	assert(sched_getaffinity(0, sizeof(available), &available) == 0);
	for (cpu = 0; cpu < CPU_SETSIZE; cpu++) {
		if (!CPU_ISSET(cpu, &available))
			continue;
		if (first < 0)
			first = cpu;
		else if (second < 0)
			second = cpu;
	}
	assert(first >= 0);

	pair = traced(first, first);
	answer = only(first);
	assert(pinned_elsewhere(pair.child, &answer));
	end(pair);

	pid = sleeper(first);
	answer = only(first);
	assert(!pinned_elsewhere(pid, &answer));
	kill(pid, SIGKILL);
	assert(waitpid(pid, NULL, 0) == pid);
	assert(!pinned_elsewhere(pid, &answer));

	pid = fork();
	assert(pid >= 0);
	if (pid == 0) {
		if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) != 0)
			_exit(CANNOT_TRACE);
		raise(SIGSTOP);
		_exit(0);
	}
	assert(waitpid(pid, &status, 0) == pid && WIFSTOPPED(status));
	keep_on(pid, first);
	keep_on(0, first);
	answer = only(first);
	assert(!pinned_elsewhere(pid, &answer));
	keep_on(0, EVERY_CPU);
	kill(pid, SIGKILL);
	assert(waitpid(pid, NULL, 0) == pid);

	if (second < 0)
		return 0;

	pair = traced(first, second);
	answer = only(second);
	assert(!pinned_elsewhere(pair.child, &answer));
	end(pair);

	pair = traced(EVERY_CPU, first);
	answer = only(first);
	assert(!pinned_elsewhere(pair.child, &answer));
	end(pair);

	pair = traced(first, first);
	answer = only(first);
	CPU_SET(second, &answer);
	assert(!pinned_elsewhere(pair.child, &answer));
	end(pair);
	return 0;
}
