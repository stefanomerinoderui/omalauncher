#include <assert.h>
#include <errno.h>
#include <linux/input.h>
#include <stdio.h>
#include <string.h>

#include "syscall/evdev.h"

static int has(const uint8_t *map, unsigned bit) { return (map[bit / 8] >> (bit % 8)) & 1; }

int main(void) {
    uint8_t out[512];
    size_t written;

    assert(evdev_answer(EVIOCGVERSION, out, sizeof(int), &written) == 0 && written == 4);
    int version;
    memcpy(&version, out, 4);
    assert(version == 0x010001);

    assert(evdev_answer(EVIOCGID, out, sizeof(struct input_id), &written) == 0 && written == 8);
    struct input_id id;
    memcpy(&id, out, sizeof id);
    assert(id.bustype == 3 && id.vendor == 0x045e && id.product == 0x028e && id.version == 0x0110);

    long n = evdev_answer(EVIOCGNAME(256), out, 256, &written);
    assert(n == (long)strlen("Microsoft X-Box 360 pad") + 1 && strcmp((char *)out, "Microsoft X-Box 360 pad") == 0);
    n = evdev_answer(EVIOCGNAME(8), out, 8, &written);
    assert(n == 8 && written == 8);

    assert(evdev_answer(EVIOCGBIT(0, 4), out, 4, &written) == 4);
    assert(has(out, EV_KEY) && has(out, EV_ABS) && has(out, EV_SYN) && has(out, EV_FF) && !has(out, EV_REL));

    n = evdev_answer(EVIOCGBIT(EV_KEY, KEY_MAX / 8 + 1), out, KEY_MAX / 8 + 1, &written);
    assert(n == KEY_MAX / 8 + 1 && has(out, BTN_SOUTH) && has(out, BTN_THUMBR) && !has(out, KEY_A) && !has(out, BTN_C));

    n = evdev_answer(EVIOCGBIT(EV_ABS, ABS_MAX / 8 + 1), out, ABS_MAX / 8 + 1, &written);
    assert(has(out, ABS_X) && has(out, ABS_RZ) && has(out, ABS_HAT0Y) && !has(out, ABS_PRESSURE));

    n = evdev_answer(EVIOCGBIT(EV_KEY, 2), out, 2, &written);
    assert(n == 2 && written == 2);

    struct input_absinfo info;
    assert(evdev_answer(EVIOCGABS(ABS_X), out, sizeof info, &written) == (long)sizeof info);
    memcpy(&info, out, sizeof info);
    assert(info.minimum == -32768 && info.maximum == 32767 && info.flat == 128);
    evdev_answer(EVIOCGABS(ABS_Z), out, sizeof info, &written);
    memcpy(&info, out, sizeof info);
    assert(info.minimum == 0 && info.maximum == 255);
    evdev_answer(EVIOCGABS(ABS_HAT0X), out, sizeof info, &written);
    memcpy(&info, out, sizeof info);
    assert(info.minimum == -1 && info.maximum == 1);

    assert(evdev_answer(EVIOCGRAB, out, 0, &written) == 0 && written == 0);
    assert(evdev_answer(EVIOCGPHYS(64), out, 64, &written) == -ENOENT);
    assert(evdev_answer(EVIOCGPROP(8), out, 8, &written) == 8);
    assert(evdev_answer(EVIOCGKEY(96), out, 96, &written) == 96);
    assert(evdev_answer(EVIOCGBIT(EV_FF, 16), out, 16, &written) == 16);
    assert(has(out, FF_RUMBLE) && !has(out, FF_PERIODIC));
    int effects;
    assert(evdev_answer(EVIOCGEFFECTS, out, sizeof(int), &written) == 0 && written == 4);
    memcpy(&effects, out, 4);
    assert(effects == 16);

    struct ff_effect effect = {.type = FF_RUMBLE, .id = -1, .replay.length = 300, .u.rumble = {0xffff, 0x4000}};
    struct evdev_rumble rumble;
    assert(evdev_upload((uint8_t *)&effect, &rumble) == 0);
    assert(effect.id == 0 && rumble.effect == 0 && rumble.strong == 0xffff && rumble.weak == 0x4000 && rumble.millis == 300);
    effect.u.rumble.strong_magnitude = 0;
    assert(evdev_upload((uint8_t *)&effect, &rumble) == 0 && effect.id == 0 && rumble.strong == 0);
    effect.id = -1;
    assert(evdev_upload((uint8_t *)&effect, &rumble) == 0 && effect.id == 1);
    effect.type = FF_CONSTANT;
    assert(evdev_upload((uint8_t *)&effect, &rumble) == -EINVAL);
    assert(evdev_answer(0x5401, out, 0, &written) == -ENOTTY);

    puts("evdev ok");
    return 0;
}
