/* Linux mmap requires page-aligned file offsets, so loaders reading unaligned Windows PE sections fall back
 * to private copies. Map one aligned copy per version in PESHARE_DIR so processes share the pages.
 * Android refuses to make a file mapping executable once any page in it was written, as relocations do. */
#define _GNU_SOURCE
#define _LARGEFILE64_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#define PAGE 4096ul
#define WORTH_SHARING (4ul << 20)
#define MAX_SHARED_SECTIONS 64
#define PAGEMAP_BATCH 512
#define PAGE_IN_MEMORY (1ull << 63)
#define PAGE_SWAPPED (1ull << 62)
#define PAGE_OF_FILE (1ull << 61)

static __thread struct {
    uintptr_t start;
    size_t size;
} made_writable;

static size_t page_up(size_t size) { return (size + PAGE - 1) & ~(PAGE - 1); }

static ssize_t plain_pread(int fd, void *target, size_t size, int64_t offset) {
#if defined(__i386__)
    uint64_t off = (uint64_t)offset;
    return syscall(SYS_pread64, fd, target, size, (uint32_t)off, (uint32_t)(off >> 32));
#else
    return syscall(SYS_pread64, fd, target, size, offset);
#endif
}

static int is_windows_binary(int fd) {
    char magic[2];
    return plain_pread(fd, magic, 2, 0) == 2 && magic[0] == 'M' && magic[1] == 'Z';
}

static uint64_t source_path_hash(int fd) {
    char link[64], target[PATH_MAX];
    snprintf(link, sizeof link, "/proc/self/fd/%d", fd);
    ssize_t len = readlink(link, target, sizeof target);
    if (len <= 0) return 0;
    uint64_t hash = 14695981039346656037ull;
    for (ssize_t i = 0; i < len; i++) {
        hash ^= (unsigned char)target[i];
        hash *= 1099511628211ull;
    }
    return hash ? hash : 1;
}

static int read_all(int fd, char *target, size_t size, int64_t offset) {
    while (size) {
        ssize_t got = plain_pread(fd, target, size, offset);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return 0;
        target += got;
        size -= (size_t)got;
        offset += got;
    }
    return 1;
}

static void prune_old_versions(const char *directory, const char *path_prefix, const char *version_prefix) {
    DIR *dir = opendir(directory);
    if (!dir) return;
    size_t path_len = strlen(path_prefix);
    size_t version_len = strlen(version_prefix);
    char candidate[PATH_MAX];
    for (struct dirent *entry; (entry = readdir(dir));) {
        if (strncmp(entry->d_name, path_prefix, path_len) != 0) continue;
        if (strncmp(entry->d_name, version_prefix, version_len) == 0) continue;
        int n = snprintf(candidate, sizeof candidate, "%s/%s", directory, entry->d_name);
        if (n > 0 && (size_t)n < sizeof candidate) unlink(candidate);
    }
    closedir(dir);
}

static int make_copy(int source, const char *directory, const char *path, const char *path_prefix, const char *version_prefix, size_t size, int64_t offset) {
    char temporary[PATH_MAX];
    snprintf(temporary, sizeof temporary, "%s.%d", path, (int)syscall(SYS_gettid));
    int fd = open(temporary, O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
    if (fd < 0) return -1;
    int done = 0;
    size_t aligned = page_up(size);
    if (posix_fallocate64(fd, 0, (off64_t)aligned) == 0) {
        void *copy = mmap64(NULL, aligned, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (copy != MAP_FAILED) {
            done = read_all(source, copy, size, offset) && msync(copy, aligned, MS_SYNC) == 0;
            munmap(copy, aligned);
        }
    }
    if (done && rename(temporary, path) == 0) {
        if (path_prefix && version_prefix) prune_old_versions(directory, path_prefix, version_prefix);
        return fd;
    }
    unlink(temporary);
    close(fd);
    return -1;
}

static int aligned_copy(int source, size_t size, int64_t offset) {
    const char *directory = getenv("PESHARE_DIR");
    struct stat64 file, copy;
    char path_prefix[32], version_prefix[160], path[PATH_MAX - 16];
    if (!directory || !*directory || offset < 0 || fstat64(source, &file) < 0 || !S_ISREG(file.st_mode)) return -1;
    if (offset + (int64_t)size > file.st_size || !is_windows_binary(source)) return -1;
    uint64_t hash = source_path_hash(source);
    snprintf(path_prefix, sizeof path_prefix, "%016llx-", (unsigned long long)hash);
    snprintf(version_prefix, sizeof version_prefix, "%s%llx-%llx-%llx-%llx.%09lx-", path_prefix, (unsigned long long)file.st_dev,
             (unsigned long long)file.st_ino, (unsigned long long)file.st_size, (unsigned long long)file.st_mtim.tv_sec,
             (unsigned long)file.st_mtim.tv_nsec);
    int length = snprintf(path, sizeof path, "%s/%s%llx-%zx", directory, version_prefix, (unsigned long long)offset, size);
    if (length < 0 || (size_t)length >= sizeof path) return -1;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        if (fstat64(fd, &copy) == 0 && copy.st_size == (off64_t)page_up(size)) {
            utimensat(AT_FDCWD, path, NULL, 0);
            return fd;
        }
        close(fd);
        return -1;
    }
    return errno == ENOENT ? make_copy(source, directory, path, hash ? path_prefix : NULL, hash ? version_prefix : NULL, size, offset) : -1;
}

static struct shared_section {
    uintptr_t start;
    size_t size;
    int copy;
} shared_sections[MAX_SHARED_SECTIONS];
static size_t shared_section_count;
static pthread_mutex_t shared_sections_lock = PTHREAD_MUTEX_INITIALIZER;

static int remember_section(void *start, size_t size, int copy) {
    pthread_mutex_lock(&shared_sections_lock);
    size_t slot = 0;
    while (slot < shared_section_count && shared_sections[slot].start != (uintptr_t)start) slot++;
    int kept = slot < MAX_SHARED_SECTIONS;
    if (kept) {
        if (slot == shared_section_count) shared_section_count++;
        else close(shared_sections[slot].copy);
        shared_sections[slot] = (struct shared_section){(uintptr_t)start, size, copy};
    }
    pthread_mutex_unlock(&shared_sections_lock);
    return kept;
}

static int maps_file_at(uintptr_t address, int fd) {
    struct stat64 file;
    if (fstat64(fd, &file) < 0) return 0;
    FILE *maps = fopen("/proc/self/maps", "re");
    if (!maps) return 0;
    char line[PATH_MAX + 128];
    int found = 0;
    while (!found && fgets(line, sizeof line, maps)) {
        unsigned long start, end;
        unsigned long long inode;
        if (sscanf(line, "%lx-%lx %*s %*s %*s %llu", &start, &end, &inode) != 3 || address < start || address >= end) continue;
        found = inode == (unsigned long long)file.st_ino;
        break;
    }
    fclose(maps);
    return found;
}

static int section_containing(uintptr_t start, size_t size, struct shared_section *found) {
    int known = 0;
    pthread_mutex_lock(&shared_sections_lock);
    for (size_t i = 0; i < shared_section_count && !known; i++) {
        *found = shared_sections[i];
        known = start >= found->start && start + size <= found->start + found->size;
    }
    pthread_mutex_unlock(&shared_sections_lock);
    return known && maps_file_at(start, found->copy);
}

static int make_private(char *start, size_t size, int protection) {
    char *copy = mmap64(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (copy == MAP_FAILED) return -1;
    memcpy(copy, start, size);
    if (syscall(SYS_mprotect, copy, size, protection) == 0) {
        __builtin___clear_cache(copy, copy + size);
        if (mremap(copy, size, size, MREMAP_MAYMOVE | MREMAP_FIXED, start) == start) return 0;
    }
    munmap(copy, size);
    return -1;
}

static int protect_run(const struct shared_section *section, char *start, size_t size, int written, int protection) {
    if (written) return make_private(start, size, protection);
    off64_t offset = (off64_t)((uintptr_t)start - section->start);
    return mmap64(start, size, protection, MAP_PRIVATE | MAP_FIXED, section->copy, offset) == start ? 0 : -1;
}

static int page_written(uint64_t entry) {
    return (entry & PAGE_SWAPPED) || ((entry & PAGE_IN_MEMORY) && !(entry & PAGE_OF_FILE));
}

static int protect_keeping_unwritten_pages_shared(char *start, size_t size, int protection) {
    struct shared_section section;
    if (!section_containing((uintptr_t)start, size, &section)) return -1;
    if (syscall(SYS_mprotect, start, size, PROT_READ) != 0) return -1;
    int pagemap = open("/proc/self/pagemap", O_RDONLY | O_CLOEXEC);
    if (pagemap < 0) return -1;
    uint64_t entries[PAGEMAP_BATCH];
    size_t pages = size / PAGE, run_start = 0, read_until = 0;
    int run_written = 0, result = 0;
    for (size_t page = 0; page < pages && result == 0; page++) {
        if (page == read_until) {
            size_t batch = pages - page < PAGEMAP_BATCH ? pages - page : PAGEMAP_BATCH;
            int64_t offset = (int64_t)(((uintptr_t)start / PAGE + page) * sizeof *entries);
            if (!read_all(pagemap, (char *)entries, batch * sizeof *entries, offset)) result = -1;
            read_until = page + batch;
        }
        int written = page_written(entries[page % PAGEMAP_BATCH]);
        if (page > 0 && written != run_written && result == 0) {
            result = protect_run(&section, start + run_start * PAGE, (page - run_start) * PAGE, run_written, protection);
            run_start = page;
        }
        run_written = written;
    }
    close(pagemap);
    if (result == 0) result = protect_run(&section, start + run_start * PAGE, (pages - run_start) * PAGE, run_written, protection);
    return result;
}

static int next_mprotect(void *start, size_t size, int protection) {
    static int (*next)(void *, size_t, int);
    if (!next) next = (int (*)(void *, size_t, int))dlsym(RTLD_NEXT, "mprotect");
    return next ? next(start, size, protection) : (int)syscall(SYS_mprotect, start, size, protection);
}

static int protect(void *start, size_t size, int protection) {
    int saved = errno;
    if (syscall(SYS_mprotect, start, size, protection) == 0) return 0;
    if (errno == EACCES && (protection & PROT_EXEC) && size &&
        protect_keeping_unwritten_pages_shared(start, page_up(size), protection) == 0) {
        errno = saved;
        return 0;
    }
    return next_mprotect(start, size, protection);
}

int mprotect(void *start, size_t size, int protection) {
    int result = protect(start, size, protection);
    int writable = result == 0 && protection == (PROT_READ | PROT_WRITE);
    made_writable.start = writable ? (uintptr_t)start : 0;
    made_writable.size = writable ? size : 0;
    return result;
}

static ssize_t shared_pread(int fd, void *target, size_t size, int64_t offset) {
    int from_loader = size >= WORTH_SHARING && (offset & (int64_t)(PAGE - 1)) != 0 && made_writable.start == (uintptr_t)target &&
                      made_writable.size == page_up(size);
    made_writable.start = 0;
    if (from_loader) {
        int saved = errno;
        int copy = aligned_copy(fd, size, offset);
        if (copy >= 0) {
            void *mapped = mmap64(target, page_up(size), PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_FIXED, copy, 0);
            if (mapped != target || !remember_section(target, page_up(size), copy)) close(copy);
            errno = saved;
            if (mapped == target) return (ssize_t)size;
        }
        errno = saved;
    }
    return plain_pread(fd, target, size, offset);
}

ssize_t pread(int fd, void *target, size_t size, off_t offset) { return shared_pread(fd, target, size, (int64_t)offset); }

ssize_t pread64(int fd, void *target, size_t size, off64_t offset) { return shared_pread(fd, target, size, (int64_t)offset); }
