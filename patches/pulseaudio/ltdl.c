#include <stddef.h>
#include <string.h>

#include "ltdl.h"

struct module_symbol {
    const char *module;
    const char *symbol;
    lt_ptr address;
};

#include "module-symbols.h"

#define SYMBOLS (sizeof(module_symbols) / sizeof(module_symbols[0]))

int lt_dlinit(void) { return 0; }

int lt_dlexit(void) { return 0; }

lt_dlhandle lt_dlopenext(const char *name) {
    for (size_t i = 0; i < SYMBOLS; i++)
        if (strcmp(module_symbols[i].module, name) == 0) return module_symbols[i].module;
    return NULL;
}

lt_ptr lt_dlsym(lt_dlhandle module, const char *symbol) {
    for (size_t i = 0; i < SYMBOLS; i++)
        if (strcmp(module_symbols[i].module, module) == 0 && strcmp(module_symbols[i].symbol, symbol) == 0) return module_symbols[i].address;
    return NULL;
}

int lt_dlclose(lt_dlhandle module) {
    (void) module;
    return 0;
}

const char *lt_dlerror(void) { return "not one of the modules in this build"; }

const char *lt_dlgetsearchpath(void) { return ""; }

int lt_dlsetsearchpath(const char *path) {
    (void) path;
    return 0;
}

int lt_dlforeachfile(const char *path, int (*visit)(const char *file, lt_ptr data), lt_ptr data) {
    (void) path;
    (void) visit;
    (void) data;
    return 0;
}
