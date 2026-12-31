#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <talloc.h>
#include <unistd.h>

#include "execve/aoxp.h"
#include "execve/ldso.h"
#include "path/binding.h"
#include "path/path.h"
#include "syscall/foreign_elf.h"
#include "syscall/foreign_runner.h"
#include "tracee/reg.h"

#define FAST_LANE "/usr/local/lib/libfastpath.so"

static ssize_t read_elf_header(const char *host_path, unsigned char header[FOREIGN_ELF_HEADER_SIZE])
{
	int fd = open(host_path, O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return -1;
	ssize_t n = read(fd, header, FOREIGN_ELF_HEADER_SIZE);
	close(fd);
	return n;
}

static bool in_rootfs(const Tracee *tracee, const char *host_path)
{
	const char *root = get_root(tracee);
	size_t length;

	if (root == NULL || root[0] != '/')
		return false;
	length = strlen(root);
	if (length == 1)
		return true;
	return strncmp(host_path, root, length) == 0 && (host_path[length] == '/' || host_path[length] == '\0');
}

static bool is_runner(Tracee *tracee, const char *runner, const char *host_path)
{
	char runner_path[PATH_MAX];

	return translate_path(tracee, runner_path, AT_FDCWD, runner, true) >= 0 && strcmp(runner_path, host_path) == 0;
}

static bool fast_lane_available(Tracee *tracee)
{
	const char *setting = getenv("PROOT_FASTPATH");
	char library[PATH_MAX];

	if (setting != NULL && strcmp(setting, "off") == 0)
		return false;
	return translate_path(tracee, library, AT_FDCWD, FAST_LANE, true) >= 0 && access(library, R_OK) == 0;
}

static int append_variable(ArrayOfXPointers *envp, const char *variable)
{
	size_t end = envp->length - 1;
	int status = resize_array_of_xpointers(envp, end, 1);

	return status < 0 ? status : write_xpointee_as_string(envp, end, variable);
}

static int preload_fast_lane(Tracee *tracee, bool drop_others, bool scrub)
{
	ArrayOfXPointers *envp;
	const bool available = fast_lane_available(tracee);
	int status;
	int index;

	if (!scrub && !available)
		return 0;

	status = fetch_array_of_xpointers(tracee, &envp, SYSARG_3, 0);
	if (status < 0)
		return status;
	if (envp->length == 0)
		return 0;

	envp->compare_xpointee = (compare_xpointee_t) compare_xpointee_env;
	index = find_xpointee(envp, "LD_PRELOAD");
	if (index < 0)
		return index;

	if ((size_t) index >= envp->length) {
		if (!available)
			return 0;
		status = append_variable(envp, "LD_PRELOAD=" FAST_LANE);
	}
	else {
		char *preload;
		status = read_xpointee_as_string(envp, (size_t) index, &preload);
		if (status < 0)
			return status;
		if (!scrub && strcmp(preload, "LD_PRELOAD=" FAST_LANE) == 0)
			return 0;
		if (!drop_others && !preload_replaceable(preload, FAST_LANE)) {
			if (!available || strstr(preload, FAST_LANE) != NULL)
				return 0;
			preload = talloc_asprintf(tracee->ctx, "LD_PRELOAD=" FAST_LANE ":%s", strchr(preload, '=') + 1);
			if (preload == NULL)
				return -ENOMEM;
			status = write_xpointee_as_string(envp, (size_t) index, preload);
		}
		else
			status = available
				? write_xpointee_as_string(envp, (size_t) index, "LD_PRELOAD=" FAST_LANE)
				: resize_array_of_xpointers(envp, (size_t) index + 1, -1);
	}
	if (status >= 0 && available && scrub)
		status = append_variable(envp, "PROOT_SCRUB_PRELOAD=1");
	if (status < 0)
		return status;

	return push_array_of_xpointers(envp, SYSARG_3);
}

int foreign_runner_expand(Tracee *tracee, char host_path[PATH_MAX], char user_path[PATH_MAX])
{
	const char *runner = getenv("PROOT_FOREIGN_RUNNER");
	unsigned char header[FOREIGN_ELF_HEADER_SIZE];
	ssize_t header_length;
	ArrayOfXPointers *argv;
	int status;

	if (runner == NULL || runner[0] != '/' || strlen(runner) >= PATH_MAX)
		return 0;
	header_length = read_elf_header(host_path, header);
	if (header_length <= 0 || !foreign_elf(header, (size_t) header_length)) {
		if (is_runner(tracee, runner, host_path))
			return preload_fast_lane(tracee, false, true);
		if (header_length > 0 && native_aarch64_elf(header, (size_t) header_length) && in_rootfs(tracee, host_path))
			return preload_fast_lane(tracee, false, false);
		return 0;
	}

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

	status = preload_fast_lane(tracee, true, true);
	if (status < 0)
		return status;

	strcpy(user_path, runner);
	status = translate_path(tracee, host_path, AT_FDCWD, runner, true);
	return status < 0 ? status : 1;
}
