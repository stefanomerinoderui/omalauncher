#include <config.h>

#include "caps.h"

/* Android kills an app that calls setresuid, and an app has no privileges to drop. */
void pa_drop_root(void) {}

void pa_drop_caps(void) {}
