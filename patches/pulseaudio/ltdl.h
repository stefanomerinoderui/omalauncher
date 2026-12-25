#pragma once

typedef const char *lt_dlhandle;
typedef void *lt_ptr;

typedef struct {
    const char *name;
    lt_ptr address;
} lt_dlsymlist;

#define LT_DLSYM_CONST const
#define LTDL_SET_PRELOADED_SYMBOLS()

extern const lt_dlsymlist lt_preloaded_symbols[];

int lt_dlinit(void);
int lt_dlexit(void);
lt_dlhandle lt_dlopenext(const char *name);
lt_ptr lt_dlsym(lt_dlhandle module, const char *symbol);
int lt_dlclose(lt_dlhandle module);
const char *lt_dlerror(void);
const char *lt_dlgetsearchpath(void);
int lt_dlsetsearchpath(const char *path);
int lt_dlforeachfile(const char *path, int (*visit)(const char *file, lt_ptr data), lt_ptr data);
