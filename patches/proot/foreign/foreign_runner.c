#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "execve/aoxp.h"
#include "execve/ldso.h"
#include "path/path.h"
#include "syscall/foreign_elf.h"
#include "syscall/foreign_runner.h"
#include "tracee/reg.h"

#define FAST_LANE "/usr/local/lib/libfastpath.so"

static bool is_foreign(const char *host_path)
{
	unsigned char header[FOREIGN_ELF_HEADER_SIZE];
	int fd = open(host_path, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return false;
	ssize_t n = read(fd, header, sizeof header);
	close(fd);
	return n > 0 && foreign_elf(header, (size_t) n);
}

static int scrub_preload(Tracee *tracee)
{
	ArrayOfXPointers *envp;
	int status;
	int index;

	status = fetch_array_of_xpointers(tracee, &envp, SYSARG_3, 0);
	if (status < 0)
		return status;

	envp->compare_xpointee = (compare_xpointee_t) compare_xpointee_env;
	index = find_xpointee(envp, "LD_PRELOAD");
	if (index < 0)
		return index;
	if ((size_t) index >= envp->length)
		return 0;

	char *preload;
	status = read_xpointee_as_string(envp, (size_t) index, &preload);
	if (status < 0)
		return status;

	if (strcmp(preload, "LD_PRELOAD=" FAST_LANE) == 0) {
		size_t end = envp->length - 1;
		status = resize_array_of_xpointers(envp, end, 1);
		if (status >= 0)
			status = write_xpointee_as_string(envp, end, "PROOT_SCRUB_PRELOAD=1");
	}
	else {
		status = resize_array_of_xpointers(envp, (size_t) index + 1, -1);
	}
	if (status < 0)
		return status;

	return push_array_of_xpointers(envp, SYSARG_3);
}

int foreign_runner_expand(Tracee *tracee, char host_path[PATH_MAX], char user_path[PATH_MAX])
{
	const char *runner = getenv("PROOT_FOREIGN_RUNNER");
	ArrayOfXPointers *argv;
	int status;

	if (runner == NULL || runner[0] != '/' || strlen(runner) >= PATH_MAX || !is_foreign(host_path))
		return 0;

	status = fetch_array_of_xpointers(tracee, &argv, SYSARG_2, 0);
	if (status < 0)
		return status;

	status = argv->length < 2 ? resize_array_of_xpointers(argv, 0, 2) : resize_array_of_xpointers(argv, 1, 1);
	if (status < 0)
		return status;

	status = write_xpointees(argv, 0, 2, runner, user_path);
	if (status < 0)
		return status;

	status = push_array_of_xpointers(argv, SYSARG_2);
	if (status < 0)
		return status;

	status = scrub_preload(tracee);
	if (status < 0)
		return status;

	strcpy(user_path, runner);
	status = translate_path(tracee, host_path, AT_FDCWD, runner, true);
	return status < 0 ? status : 1;
}
