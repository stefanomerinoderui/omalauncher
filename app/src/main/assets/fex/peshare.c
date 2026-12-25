/* Linux mmap requires page-aligned file offsets, so loaders reading unaligned Windows PE sections fall back
 * to private copies. Map one aligned copy per version in PESHARE_DIR so processes share the pages. */
#define _GNU_SOURCE
#define _LARGEFILE64_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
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

int mprotect(void *start, size_t size, int protection) {
    int result = (int)syscall(SYS_mprotect, start, size, protection);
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
            close(copy);
            errno = saved;
            if (mapped == target) return (ssize_t)size;
        }
        errno = saved;
    }
    return plain_pread(fd, target, size, offset);
}

ssize_t pread(int fd, void *target, size_t size, off_t offset) { return shared_pread(fd, target, size, (int64_t)offset); }

ssize_t pread64(int fd, void *target, size_t size, off64_t offset) { return shared_pread(fd, target, size, (int64_t)offset); }
