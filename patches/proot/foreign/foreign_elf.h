#ifndef FOREIGN_ELF_H
#define FOREIGN_ELF_H

#include <stdbool.h>
#include <stddef.h>

#define FOREIGN_ELF_HEADER_SIZE 20

bool foreign_elf(const unsigned char *header, size_t length);
bool native_aarch64_elf(const unsigned char *header, size_t length);
bool preload_replaceable(const char *variable, const char *library);

#endif
