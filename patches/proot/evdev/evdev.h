#ifndef EVDEV_H
#define EVDEV_H

#include <stddef.h>
#include <stdint.h>

long evdev_answer(unsigned long cmd, uint8_t *out, size_t capacity, size_t *written);

#endif
