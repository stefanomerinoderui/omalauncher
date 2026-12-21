#include <string.h>

#include "syscall/foreign_elf.h"

enum { EM_386_MACHINE = 3, EM_X86_64_MACHINE = 62 };

bool foreign_elf(const unsigned char *header, size_t length)
{
	if (length < FOREIGN_ELF_HEADER_SIZE)
		return false;
	if (header[0] != 0x7f || header[1] != 'E' || header[2] != 'L' || header[3] != 'F')
		return false;
	unsigned machine = header[5] == 2 ? (unsigned) header[18] << 8 | header[19] : (unsigned) header[19] << 8 | header[18];
	return machine == EM_386_MACHINE || machine == EM_X86_64_MACHINE;
}

bool preload_replaceable(const char *variable, const char *library)
{
	const char *value = strchr(variable, '=');
	if (value == NULL)
		return false;
	value++;
	return value[strspn(value, ": ")] == '\0' || strcmp(value, library) == 0;
}
