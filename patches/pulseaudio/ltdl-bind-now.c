#include <ltdl.h>

#include "ltdl-bind-now.h"

void pa_ltdl_init(void) { lt_dlinit(); }

void pa_ltdl_done(void) { lt_dlexit(); }
