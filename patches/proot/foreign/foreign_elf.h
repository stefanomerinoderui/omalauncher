#ifndef FOREIGN_ELF_H
#define FOREIGN_ELF_H

#include <stdbool.h>
#include <stddef.h>

#define FOREIGN_ELF_HEADER_SIZE 20

bool foreign_elf(const unsigned char *header, size_t length);

#endif
