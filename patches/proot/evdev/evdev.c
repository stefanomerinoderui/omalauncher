#include "syscall/evdev.h"

#include <errno.h>
#include <linux/input.h>
#include <string.h>

#define NAME "Microsoft X-Box 360 pad"
#define BUS_USB_ID 0x0003
#define VENDOR 0x045e
#define PRODUCT 0x028e
#define PAD_VERSION 0x0110
#define DRIVER_VERSION 0x010001

static const uint16_t buttons[] = {
    BTN_SOUTH, BTN_EAST, BTN_NORTH, BTN_WEST, BTN_TL, BTN_TR, BTN_SELECT, BTN_START, BTN_MODE, BTN_THUMBL, BTN_THUMBR,
};

static const uint16_t axes[] = {ABS_X, ABS_Y, ABS_Z, ABS_RX, ABS_RY, ABS_RZ, ABS_HAT0X, ABS_HAT0Y};

static void set_bit(uint8_t *bitmap, size_t size, unsigned bit) {
    if (bit / 8 < size) bitmap[bit / 8] |= 1u << (bit % 8);
}

static long give(uint8_t *out, size_t capacity, size_t *written, const void *data, size_t length) {
    size_t n = length < capacity ? length : capacity;
    memcpy(out, data, n);
    *written = n;
    return (long)n;
}

static long give_zeros(uint8_t *out, size_t capacity, size_t *written, size_t length) {
    size_t n = length < capacity ? length : capacity;
    memset(out, 0, n);
    *written = n;
    return (long)n;
}

static long give_bitmap(uint8_t *out, size_t capacity, size_t *written, unsigned type) {
    size_t n = capacity;
    uint8_t map[96] = {0};
    size_t length = 0;
    if (type == 0) {
        set_bit(map, sizeof map, EV_SYN);
        set_bit(map, sizeof map, EV_KEY);
        set_bit(map, sizeof map, EV_ABS);
        set_bit(map, sizeof map, EV_FF);
        length = EV_MAX / 8 + 1;
    } else if (type == EV_KEY) {
        for (size_t i = 0; i < sizeof buttons / sizeof *buttons; i++) set_bit(map, sizeof map, buttons[i]);
        length = KEY_MAX / 8 + 1;
    } else if (type == EV_ABS) {
        for (size_t i = 0; i < sizeof axes / sizeof *axes; i++) set_bit(map, sizeof map, axes[i]);
        length = ABS_MAX / 8 + 1;
    } else if (type == EV_FF) {
        set_bit(map, sizeof map, FF_RUMBLE);
        length = FF_MAX / 8 + 1;
    } else {
        length = 8;
    }
    if (n > length) n = length;
    memcpy(out, map, n);
    *written = n;
    return (long)n;
}

static void absolute(unsigned axis, struct input_absinfo *info) {
    memset(info, 0, sizeof *info);
    switch (axis) {
    case ABS_X:
    case ABS_Y:
    case ABS_RX:
    case ABS_RY:
        info->minimum = -32768;
        info->maximum = 32767;
        info->fuzz = 16;
        info->flat = 128;
        break;
    case ABS_Z:
    case ABS_RZ:
        info->maximum = 255;
        break;
    case ABS_HAT0X:
    case ABS_HAT0Y:
        info->minimum = -1;
        info->maximum = 1;
        break;
    default:
        break;
    }
}

static long give_string(uint8_t *out, size_t capacity, size_t *written, const char *text) {
    return give(out, capacity, written, text, strlen(text) + 1);
}

long evdev_upload(uint8_t effect[RUMBLE_EFFECT_SIZE], struct evdev_rumble *rumble) {
    static int16_t next;
    uint16_t type;
    int16_t id;

    memcpy(&type, effect, sizeof type);
    memcpy(&id, effect + offsetof(struct ff_effect, id), sizeof id);
    if (type != FF_RUMBLE || id >= RUMBLE_EFFECTS || id < -1) return -EINVAL;
    if (id == -1) {
        id = next;
        next = (int16_t)((next + 1) % RUMBLE_EFFECTS);
        memcpy(effect + offsetof(struct ff_effect, id), &id, sizeof id);
    }
    memcpy(&rumble->strong, effect + offsetof(struct ff_effect, u.rumble.strong_magnitude), sizeof rumble->strong);
    memcpy(&rumble->weak, effect + offsetof(struct ff_effect, u.rumble.weak_magnitude), sizeof rumble->weak);
    memcpy(&rumble->millis, effect + offsetof(struct ff_effect, replay.length), sizeof rumble->millis);
    rumble->effect = (uint16_t)id;
    return 0;
}

long evdev_answer(unsigned long cmd, uint8_t *out, size_t capacity, size_t *written) {
    *written = 0;
    if (_IOC_TYPE(cmd) != 'E') return -ENOTTY;
    const unsigned nr = _IOC_NR(cmd);
    const int reads = (_IOC_DIR(cmd) & _IOC_READ) != 0;

    if (nr >= 0x20 && nr <= 0x3f && reads) return give_bitmap(out, capacity, written, nr - 0x20);

    if (nr >= 0x40 && nr <= 0x7f && reads) {
        struct input_absinfo info;
        absolute(nr - 0x40, &info);
        return give(out, capacity, written, &info, sizeof info);
    }

    if (!reads) {
        switch (nr) {
        case 0x03:
        case 0x90:
        case 0x91:
        case 0xa0:
            return 0;
        default:
            return nr >= 0xc0 && nr <= 0xff ? 0 : -EINVAL;
        }
    }

    switch (nr) {
    case 0x01: {
        int version = DRIVER_VERSION;
        return give(out, capacity, written, &version, sizeof version) > 0 ? 0 : -EINVAL;
    }
    case 0x02: {
        struct input_id id = {BUS_USB_ID, VENDOR, PRODUCT, PAD_VERSION};
        return give(out, capacity, written, &id, sizeof id) > 0 ? 0 : -EINVAL;
    }
    case 0x03: {
        int repeat[2] = {250, 33};
        return give(out, capacity, written, repeat, sizeof repeat) > 0 ? 0 : -EINVAL;
    }
    case 0x06:
        return give_string(out, capacity, written, NAME);
    case 0x07:
    case 0x08:
        return -ENOENT;
    case 0x09:
        return give_zeros(out, capacity, written, 8);
    case 0x18:
        return give_zeros(out, capacity, written, KEY_MAX / 8 + 1);
    case 0x19:
        return give_zeros(out, capacity, written, LED_MAX / 8 + 1);
    case 0x1a:
        return give_zeros(out, capacity, written, SND_MAX / 8 + 1);
    case 0x1b:
        return give_zeros(out, capacity, written, SW_MAX / 8 + 1);
    case 0x84: {
        int effects = RUMBLE_EFFECTS;
        return give(out, capacity, written, &effects, sizeof effects) > 0 ? 0 : -EINVAL;
    }
    default:
        return -EINVAL;
    }
}
