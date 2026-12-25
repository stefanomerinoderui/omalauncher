/* Android hides /proc/net/tcp from apps, so lsof -i finds nothing; borrow each process's sockets with
   pidfd_getfd and read their real addresses instead. Anything else goes to the original lsof. */
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <netinet/in.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef SYS_pidfd_open
#define SYS_pidfd_open 434
#define SYS_pidfd_getfd 438
#endif

struct endpoint {
    char host[INET6_ADDRSTRLEN];
    int port;
    int ipv6;
};

struct filter {
    int has_host;
    char host[INET6_ADDRSTRLEN];
    int has_port;
    int port;
};

enum format { FORMAT_TABLE, FORMAT_TERSE, FORMAT_FIELDS };

static int endpoint_of(const struct sockaddr_storage *address, struct endpoint *out) {
    if (address->ss_family == AF_INET) {
        const struct sockaddr_in *v4 = (const void *)address;
        if (!inet_ntop(AF_INET, &v4->sin_addr, out->host, sizeof out->host)) return 0;
        out->port = ntohs(v4->sin_port);
        out->ipv6 = 0;
        return 1;
    }
    if (address->ss_family != AF_INET6) return 0;
    const struct sockaddr_in6 *v6 = (const void *)address;
    if (IN6_IS_ADDR_V4MAPPED(&v6->sin6_addr)) {
        if (!inet_ntop(AF_INET, &v6->sin6_addr.s6_addr[12], out->host, sizeof out->host)) return 0;
        out->ipv6 = 0;
    } else {
        if (!inet_ntop(AF_INET6, &v6->sin6_addr, out->host, sizeof out->host)) return 0;
        out->ipv6 = 1;
    }
    out->port = ntohs(v6->sin6_port);
    return 1;
}

static int tcp_endpoints(int fd, struct endpoint *local, struct endpoint *remote, int *connected, int *listening) {
    int protocol = 0, acceptconn = 0;
    socklen_t size = sizeof protocol;
    if (getsockopt(fd, SOL_SOCKET, SO_PROTOCOL, &protocol, &size) || protocol != IPPROTO_TCP) return 0;
    size = sizeof acceptconn;
    *listening = getsockopt(fd, SOL_SOCKET, SO_ACCEPTCONN, &acceptconn, &size) == 0 && acceptconn != 0;
    struct sockaddr_storage address;
    size = sizeof address;
    if (getsockname(fd, (void *)&address, &size) || !endpoint_of(&address, local)) return 0;
    size = sizeof address;
    *connected = getpeername(fd, (void *)&address, &size) == 0 && endpoint_of(&address, remote);
    return 1;
}

static int matches_endpoint(const struct endpoint *ep, const struct filter *wanted) {
    if (wanted->has_port && ep->port != wanted->port) return 0;
    if (wanted->has_host && strcasecmp(ep->host, wanted->host) != 0) return 0;
    return 1;
}

static int parse_port(const char *text, int *out) {
    if (!*text) return 0;
    char *end = NULL;
    long value = strtol(text, &end, 10);
    if (*end || value <= 0 || value > 65535) return 0;
    *out = (int)value;
    return 1;
}

static int parse_spec(const char *spec, struct filter *out) {
    if (!strncasecmp(spec, "TCP", 3)) spec += 3;
    else if (strncasecmp(spec, "4TCP", 4) == 0 || strncasecmp(spec, "6TCP", 4) == 0) spec += 4;
    if (!*spec) return 1;
    if (*spec == '@') {
        spec++;
        const char *colon = NULL;
        if (*spec == '[') {
            const char *close = strchr(spec + 1, ']');
            if (!close || (close[1] && close[1] != ':')) return 0;
            size_t len = (size_t)(close - (spec + 1));
            if (!len || len >= sizeof out->host) return 0;
            memcpy(out->host, spec + 1, len);
            out->host[len] = '\0';
            out->has_host = 1;
            colon = close[1] == ':' ? close + 1 : NULL;
        } else {
            colon = strrchr(spec, ':');
            size_t len = colon ? (size_t)(colon - spec) : strlen(spec);
            if (!len || len >= sizeof out->host) return 0;
            memcpy(out->host, spec, len);
            out->host[len] = '\0';
            out->has_host = 1;
        }
        if (!colon) return 1;
        spec = colon;
    }
    if (*spec == ':') {
        out->has_port = 1;
        return parse_port(spec + 1, &out->port);
    }
    return 0;
}

static void read_process_info(int pid, int *parent, unsigned *uid, char *comm, size_t comm_size) {
    char path[64], line[256];
    struct stat owner = {0};
    *parent = 0;
    snprintf(comm, comm_size, "?");
    snprintf(path, sizeof path, "/proc/%d", pid);
    stat(path, &owner);
    *uid = owner.st_uid;
    snprintf(path, sizeof path, "/proc/%d/status", pid);
    FILE *status = fopen(path, "r");
    if (status) {
        while (fgets(line, sizeof line, status)) {
            sscanf(line, "Name:\t%31[^\n]", comm);
            sscanf(line, "PPid: %d", parent);
        }
        fclose(status);
    }
}

static int list_process(int pid, const struct filter *wanted, enum format fmt, int *printed_header) {
    char path[64];
    snprintf(path, sizeof path, "/proc/%d/fd", pid);
    DIR *fds = opendir(path);
    if (!fds) return 0;
    int process = syscall(SYS_pidfd_open, pid, 0), found = 0;
    int parent = 0;
    unsigned uid = 0;
    char comm[32];
    for (struct dirent *entry; process >= 0 && (entry = readdir(fds));) {
        if (!isdigit((unsigned char)entry->d_name[0])) continue;
        int copy = syscall(SYS_pidfd_getfd, process, atoi(entry->d_name), 0);
        if (copy < 0) continue;
        struct endpoint local, remote;
        int connected = 0, listening = 0;
        if (tcp_endpoints(copy, &local, &remote, &connected, &listening) &&
            (matches_endpoint(&local, wanted) || (connected && matches_endpoint(&remote, wanted)))) {
            if (!found++) {
                read_process_info(pid, &parent, &uid, comm, sizeof comm);
                if (fmt == FORMAT_TERSE) printf("%d\n", pid);
                else if (fmt == FORMAT_FIELDS) printf("p%d\nR%d\nu%u\n", pid, parent, uid);
            }
            if (fmt == FORMAT_FIELDS) {
                printf("f%s\nn%s:%d", entry->d_name, local.host, local.port);
                if (connected) printf("->%s:%d", remote.host, remote.port);
                putchar('\n');
            } else if (fmt == FORMAT_TABLE) {
                if (!(*printed_header)++) puts("COMMAND            PID   USER   FD TYPE NAME");
                printf("%-15.15s %6d %6u %3su IPv%d %s:%d", comm, pid, uid, entry->d_name, local.ipv6 ? 6 : 4, local.host, local.port);
                if (connected) printf("->%s:%d (ESTABLISHED)\n", remote.host, remote.port);
                else if (listening) puts(" (LISTEN)");
                else putchar('\n');
            }
        }
        close(copy);
    }
    if (process >= 0) close(process);
    closedir(fds);
    return found;
}

static int run_original(int argc, char **argv) {
    char self[4096], original[4112];
    ssize_t length = readlink("/proc/self/exe", self, sizeof self - 1);
    if (length > 0) {
        self[length] = '\0';
        snprintf(original, sizeof original, "%s.real", self);
        if (access(original, X_OK) == 0) {
            argv[0] = original;
            execv(original, argv);
            char **command = calloc((size_t)argc + 2, sizeof *command);
            if (!command) { perror("lsof"); return 1; }
            command[0] = "FEX";
            command[1] = original;
            memcpy(command + 2, argv + 1, (size_t)(argc - 1) * sizeof *command);
            execvp(command[0], command);
            perror(original);
            return 1;
        }
    }
    const char *system_lsof = getenv("LSOF_REAL");
    if (!system_lsof || !*system_lsof) system_lsof = "/usr/bin/lsof";
    if ((length <= 0 || strcmp(self, system_lsof) != 0) && access(system_lsof, X_OK) == 0) {
        argv[0] = (char *)system_lsof;
        execv(system_lsof, argv);
        perror(system_lsof);
        return 1;
    }
    fprintf(stderr, "lsof: %s isn't installed\n", system_lsof);
    return 127;
}

int main(int argc, char **argv) {
    struct filter wanted = {0};
    enum format fmt = FORMAT_TABLE;
    int internet = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-P") || !strcmp(argv[i], "-n") || !strcmp(argv[i], "-Pn") || !strcmp(argv[i], "-nP")) continue;
        if (!strcmp(argv[i], "-t")) {
            fmt = FORMAT_TERSE;
            continue;
        }
        if (!strncmp(argv[i], "-F", 2)) {
            if (!argv[i][2] && ++i >= argc) return run_original(argc, argv);
            fmt = FORMAT_FIELDS;
            continue;
        }
        if (!strncmp(argv[i], "-i", 2)) {
            if (internet++) return run_original(argc, argv);
            const char *spec = argv[i] + 2;
            if (!*spec && i + 1 < argc && argv[i + 1][0] != '-') spec = argv[++i];
            if (*spec && !parse_spec(spec, &wanted)) return run_original(argc, argv);
            continue;
        }
        return run_original(argc, argv);
    }
    if (!internet) return run_original(argc, argv);
    DIR *processes = opendir("/proc");
    if (!processes) { perror("/proc"); return 1; }
    int found = 0, printed_header = 0;
    for (struct dirent *entry; (entry = readdir(processes));) {
        if (isdigit((unsigned char)entry->d_name[0])) {
            found += list_process(atoi(entry->d_name), &wanted, fmt, &printed_header);
        }
    }
    closedir(processes);
    return found ? 0 : 1;
}
