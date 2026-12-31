#include <assert.h>
#include <string.h>

#include "syscall/foreign_elf.h"

static void header(unsigned char *out, unsigned machine)
{
	memset(out, 0, FOREIGN_ELF_HEADER_SIZE);
	memcpy(out, "\x7f" "ELF", 4);
	out[4] = 2;
	out[5] = 1;
	out[18] = machine & 0xff;
	out[19] = machine >> 8;
}

int main(void)
{
	unsigned char h[FOREIGN_ELF_HEADER_SIZE];

	header(h, 62);
	assert(foreign_elf(h, sizeof h));
	assert(!native_aarch64_elf(h, sizeof h));
	header(h, 3);
	assert(foreign_elf(h, sizeof h));
	assert(!native_aarch64_elf(h, sizeof h));
	header(h, 183);
	assert(!foreign_elf(h, sizeof h));
	assert(native_aarch64_elf(h, sizeof h));
	header(h, 62);
	assert(!foreign_elf(h, sizeof h - 1));
	assert(!native_aarch64_elf(h, sizeof h - 1));
	memcpy(h, "#!/b", 4);
	assert(!foreign_elf(h, sizeof h));
	assert(!native_aarch64_elf(h, sizeof h));

	assert(preload_replaceable("LD_PRELOAD=", "/lane.so"));
	assert(preload_replaceable("LD_PRELOAD=: ", "/lane.so"));
	assert(preload_replaceable("LD_PRELOAD=/lane.so", "/lane.so"));
	assert(!preload_replaceable("LD_PRELOAD=/other.so", "/lane.so"));
	assert(!preload_replaceable("LD_PRELOAD=/lane.so:/other.so", "/lane.so"));
	return 0;
}
