#include <stdlib.h>
#include <sys/sysmacros.h>
#include <string.h>
#include <unistd.h>

struct udev { int refs; };
struct udev_list_entry { const char *name; };
struct udev_enumerate { int input; struct udev_list_entry entry; };
struct udev_monitor { int refs; int fds[2]; };
struct udev_device { int refs; int is_event; const char *syspath; };

static const char INPUT_UEVENT[] =
    "PRODUCT=3/45e/28e/110\n"
    "NAME=\"Xbox 360 Controller\"\n"
    "PHYS=\"omalauncher/input0\"\n"
    "UNIQ=\"\"\n"
    "PROP=0\n"
    "EV=20000b\n";

static struct udev_device event_device = {1, 1, "/sys/devices/virtual/input/input0/event0"};
static struct udev_device input_device = {1, 0, "/sys/devices/virtual/input/input0"};

struct udev *udev_new(void) {
    struct udev *u = calloc(1, sizeof *u);
    if (u) u->refs = 1;
    return u;
}

struct udev *udev_ref(struct udev *u) {
    if (u) u->refs++;
    return u;
}

struct udev *udev_unref(struct udev *u) {
    if (u && --u->refs == 0) free(u);
    return NULL;
}

struct udev_device *udev_device_new_from_syspath(struct udev *u, const char *syspath) {
    (void) u;
    size_t length = syspath ? strlen(syspath) : 0;
    while (length > 1 && syspath[length - 1] == '/') length--;
    if (length >= 6 && strncmp(syspath + length - 6, "event0", 6) == 0) return &event_device;
    if (length >= 6 && strncmp(syspath + length - 6, "input0", 6) == 0) return &input_device;
    return NULL;
}

struct udev_device *udev_device_ref(struct udev_device *d) {
    return d;
}

struct udev_device *udev_device_unref(struct udev_device *d) {
    (void) d;
    return NULL;
}

const char *udev_device_get_devnode(struct udev_device *d) {
    return d && d->is_event ? "/dev/input/event0" : NULL;
}

const char *udev_device_get_syspath(struct udev_device *d) {
    return d ? d->syspath : NULL;
}

const char *udev_device_get_subsystem(struct udev_device *d) {
    return d ? "input" : NULL;
}

const char *udev_device_get_sysnum(struct udev_device *d) {
    return d ? "0" : NULL;
}

const char *udev_device_get_action(struct udev_device *d) {
    (void) d;
    return NULL;
}

const char *udev_device_get_property_value(struct udev_device *d, const char *key) {
    if (!d || !key) return NULL;
    if (strcmp(key, "ID_INPUT") == 0 || strcmp(key, "ID_INPUT_JOYSTICK") == 0) return "1";
    return NULL;
}

const char *udev_device_get_sysattr_value(struct udev_device *d, const char *name) {
    if (d && !d->is_event && name && strcmp(name, "uevent") == 0) return INPUT_UEVENT;
    return NULL;
}

struct udev_device *udev_device_get_parent_with_subsystem_devtype(struct udev_device *d, const char *subsystem, const char *devtype) {
    (void) devtype;
    if (d && d->is_event && subsystem && strcmp(subsystem, "input") == 0) return &input_device;
    return NULL;
}

struct udev_enumerate *udev_enumerate_new(struct udev *u) {
    (void) u;
    return calloc(1, sizeof(struct udev_enumerate));
}

struct udev_enumerate *udev_enumerate_unref(struct udev_enumerate *e) {
    free(e);
    return NULL;
}

int udev_enumerate_add_match_subsystem(struct udev_enumerate *e, const char *subsystem) {
    if (e && subsystem && strcmp(subsystem, "input") == 0) e->input = 1;
    return 0;
}

int udev_enumerate_add_match_sysattr(struct udev_enumerate *e, const char *name, const char *value) {
    (void) e;
    (void) name;
    (void) value;
    return 0;
}

int udev_enumerate_add_match_property(struct udev_enumerate *e, const char *name, const char *value) {
    (void) e;
    (void) name;
    (void) value;
    return 0;
}

int udev_enumerate_scan_devices(struct udev_enumerate *e) {
    if (e) e->entry.name = event_device.syspath;
    return 0;
}

struct udev_list_entry *udev_enumerate_get_list_entry(struct udev_enumerate *e) {
    return e && e->input ? &e->entry : NULL;
}

struct udev_list_entry *udev_list_entry_get_next(struct udev_list_entry *entry) {
    (void) entry;
    return NULL;
}

const char *udev_list_entry_get_name(struct udev_list_entry *entry) {
    return entry ? entry->name : NULL;
}

const char *udev_list_entry_get_value(struct udev_list_entry *entry) {
    (void) entry;
    return NULL;
}

const char *udev_device_get_driver(struct udev_device *d) {
    (void) d;
    return NULL;
}

dev_t udev_device_get_devnum(struct udev_device *d) {
    return d && d->is_event ? makedev(13, 64) : makedev(0, 0);
}

struct udev_device *udev_device_new_from_devnum(struct udev *u, char type, dev_t devnum) {
    (void) u;
    return type == 'c' && devnum == makedev(13, 64) ? &event_device : NULL;
}

struct udev_monitor *udev_monitor_new_from_netlink(struct udev *u, const char *name) {
    (void) u;
    (void) name;
    struct udev_monitor *m = calloc(1, sizeof *m);
    if (!m) return NULL;
    if (pipe(m->fds) != 0) {
        free(m);
        return NULL;
    }
    return m;
}

int udev_monitor_filter_add_match_subsystem_devtype(struct udev_monitor *m, const char *subsystem, const char *devtype) {
    (void) m;
    (void) subsystem;
    (void) devtype;
    return 0;
}

int udev_monitor_enable_receiving(struct udev_monitor *m) {
    (void) m;
    return 0;
}

int udev_monitor_get_fd(struct udev_monitor *m) {
    return m ? m->fds[0] : -1;
}

struct udev_device *udev_monitor_receive_device(struct udev_monitor *m) {
    (void) m;
    return NULL;
}

struct udev_monitor *udev_monitor_unref(struct udev_monitor *m) {
    if (m) {
        close(m->fds[0]);
        close(m->fds[1]);
        free(m);
    }
    return NULL;
}
