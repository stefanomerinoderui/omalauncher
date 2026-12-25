#ifndef EVDEV_H
#define EVDEV_H

#include <stddef.h>
#include <stdint.h>

long evdev_answer(unsigned long cmd, uint8_t *out, size_t capacity, size_t *written);

#define RUMBLE_EFFECTS 16
#define RUMBLE_EFFECT_SIZE 20

struct evdev_rumble {
    uint16_t strong;
    uint16_t weak;
    uint16_t millis;
    uint16_t effect;
};

long evdev_upload(uint8_t effect[RUMBLE_EFFECT_SIZE], struct evdev_rumble *rumble);

#endif
