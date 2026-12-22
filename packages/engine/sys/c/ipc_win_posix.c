/* Loopback-only (127.0.0.1) non-blocking TCP IPC server + local HTTP helper. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <ctype.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
typedef SOCKET msys_sock_t;
#define MSYS_INVALID_SOCK INVALID_SOCKET
#define msys_closesock(s) closesocket(s)
#define MSYS_SHUT_WR SD_SEND
#else
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
typedef int msys_sock_t;
#define MSYS_INVALID_SOCK (-1)
#define msys_closesock(s) close(s)
#define MSYS_SHUT_WR SHUT_WR
#endif

#define MSYS_IPC_MAX_CLIENTS 8
#define MSYS_IPC_BUF_CAP 65536

typedef struct MsysIpcClient {
    msys_sock_t fd;
    int active;
    int waiting_resp;
    size_t len;
    uint8_t buf[MSYS_IPC_BUF_CAP];
} MsysIpcClient;

static msys_sock_t g_listen_fd = MSYS_INVALID_SOCK;
static MsysIpcClient g_clients[MSYS_IPC_MAX_CLIENTS];
#ifdef _WIN32
static int g_wsa_ready = 0;
#endif

static int msys_net_init(void) {
#ifdef _WIN32
    if (!g_wsa_ready) {
        WSADATA wsa;
        if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return 0;
        g_wsa_ready = 1;
    }
#endif
    return 1;
}

static int msys_set_nonblock(msys_sock_t s) {
#ifdef _WIN32
    u_long one = 1;
    return ioctlsocket(s, FIONBIO, &one) == 0;
#else
    int fl = fcntl(s, F_GETFL, 0);
    if (fl < 0) return 0;
    return fcntl(s, F_SETFL, fl | O_NONBLOCK) == 0;
#endif
}

static void msys_tune_sock(msys_sock_t s) {
    int one = 1;
    setsockopt(s, IPPROTO_TCP, TCP_NODELAY, (const char *)&one, (int)sizeof(one));
#ifdef __APPLE__
    setsockopt(s, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
#endif
}

static int msys_would_block(void) {
#ifdef _WIN32
    int e = WSAGetLastError();
    return e == WSAEWOULDBLOCK || e == WSAEINPROGRESS || e == WSAEINTR;
#else
    return errno == EAGAIN || errno == EWOULDBLOCK || errno == EINPROGRESS || errno == EINTR;
#endif
}

static uint64_t msys_now_ms(void) {
#ifdef _WIN32
    return (uint64_t)GetTickCount64();
#else
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000u + (uint64_t)(ts.tv_nsec / 1000000L);
#endif
}

/* Wait for readability (want_write=0) or writability (want_write=1).
 * Returns 1 if ready, 0 on timeout, -1 on error. */
static int msys_wait_sock(msys_sock_t s, int want_write, int timeout_ms) {
    if (timeout_ms < 0) timeout_ms = 0;
#ifdef _WIN32
    fd_set set;
    FD_ZERO(&set);
    FD_SET(s, &set);
    struct timeval tv;
    tv.tv_sec = timeout_ms / 1000;
    tv.tv_usec = (timeout_ms % 1000) * 1000;
    int r = want_write ? select(0, NULL, &set, NULL, &tv) : select(0, &set, NULL, NULL, &tv);
    return r > 0 ? 1 : (r == 0 ? 0 : -1);
#else
    struct pollfd pfd;
    pfd.fd = s;
    pfd.events = want_write ? POLLOUT : POLLIN;
    pfd.revents = 0;
    int r = poll(&pfd, 1, timeout_ms);
    if (r < 0) return errno == EINTR ? 0 : -1;
    if (r == 0) return 0;
    if ((pfd.revents & POLLNVAL) != 0) return -1;
    return 1;
#endif
}

static void msys_close_client(int idx) {
    if (idx < 0 || idx >= MSYS_IPC_MAX_CLIENTS) return;
    if (g_clients[idx].active && g_clients[idx].fd != MSYS_INVALID_SOCK) {
        msys_closesock(g_clients[idx].fd);
    }
    g_clients[idx].fd = MSYS_INVALID_SOCK;
    g_clients[idx].active = 0;
    g_clients[idx].waiting_resp = 0;
    g_clients[idx].len = 0;
}

void msys_ipc_close(void) {
    for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
        msys_close_client(i);
    }
    if (g_listen_fd != MSYS_INVALID_SOCK) {
        msys_closesock(g_listen_fd);
        g_listen_fd = MSYS_INVALID_SOCK;
    }
}

int32_t msys_ipc_listen(uint32_t requested_port) {
    if (requested_port > 65535u) return -1;
    if (!msys_net_init()) return -2;
    msys_ipc_close();

    msys_sock_t s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == MSYS_INVALID_SOCK) return -3;

    int one = 1;
#ifdef _WIN32
    setsockopt(s, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (const char *)&one, (int)sizeof(one));
#else
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
#endif
    msys_tune_sock(s);
    if (!msys_set_nonblock(s)) {
        msys_closesock(s);
        return -4;
    }

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons((uint16_t)requested_port);
    if (bind(s, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        msys_closesock(s);
        return -5;
    }
    if (listen(s, MSYS_IPC_MAX_CLIENTS) != 0) {
        msys_closesock(s);
        return -6;
    }

    struct sockaddr_in bound;
    memset(&bound, 0, sizeof(bound));
#ifdef _WIN32
    int blen = (int)sizeof(bound);
#else
    socklen_t blen = (socklen_t)sizeof(bound);
#endif
    if (getsockname(s, (struct sockaddr *)&bound, &blen) != 0) {
        msys_closesock(s);
        return -7;
    }
    g_listen_fd = s;
    return (int32_t)ntohs(bound.sin_port);
}

/* Returns 1 if buf[0..len] holds a complete HTTP message (sets *total_out),
 * 0 if incomplete, -1 if malformed/oversized. */
static int msys_http_complete(const uint8_t *buf, size_t len, size_t max_cap, size_t *total_out, int *has_cl_out) {
    if (has_cl_out) *has_cl_out = 0;
    size_t hdr_end = 0;
    for (size_t i = 0; i + 3 < len; i++) {
        if (buf[i] == '\r' && buf[i + 1] == '\n' && buf[i + 2] == '\r' && buf[i + 3] == '\n') {
            hdr_end = i + 4;
            break;
        }
    }
    if (hdr_end == 0) {
        return len >= max_cap ? -1 : 0;
    }

    size_t content_len = 0;
    const char *key = "content-length:";
    const size_t key_len = 15;
    size_t pos = 0;
    while (pos < hdr_end) {
        size_t line_end = pos;
        while (line_end + 1 < hdr_end && !(buf[line_end] == '\r' && buf[line_end + 1] == '\n')) {
            line_end++;
        }
        size_t line_len = line_end - pos;
        if (line_len >= key_len) {
            int match = 1;
            for (size_t k = 0; k < key_len; k++) {
                if (tolower((unsigned char)buf[pos + k]) != (unsigned char)key[k]) {
                    match = 0;
                    break;
                }
            }
            if (match) {
                size_t p = pos + key_len;
                while (p < line_end && (buf[p] == ' ' || buf[p] == '\t')) p++;
                size_t val = 0;
                int digits = 0;
                while (p < line_end && isdigit((unsigned char)buf[p])) {
                    size_t d = (size_t)(buf[p] - '0');
                    if (val > (max_cap - d) / 10u) return -1;
                    val = val * 10u + d;
                    digits = 1;
                    p++;
                }
                if (!digits) return -1;
                content_len = val;
                if (has_cl_out) *has_cl_out = 1;
            }
        }
        pos = line_end + 2;
    }

    if (content_len > max_cap - hdr_end) return -1;
    size_t total = hdr_end + content_len;
    if (len < total) return 0;
    *total_out = total;
    return 1;
}

static int msys_send_all(msys_sock_t s, const uint8_t *data, size_t len, uint32_t timeout_ms) {
    size_t sent = 0;
    uint64_t start = msys_now_ms();
    int flags = 0;
#if !defined(_WIN32) && !defined(__APPLE__)
    flags = MSG_NOSIGNAL;
#endif
    while (sent < len) {
        size_t chunk = len - sent;
        if (chunk > (size_t)INT32_MAX) chunk = (size_t)INT32_MAX;
#ifdef _WIN32
        int n = send(s, (const char *)(data + sent), (int)chunk, flags);
#else
        ssize_t n = send(s, data + sent, chunk, flags);
#endif
        if (n > 0) {
            sent += (size_t)n;
            continue;
        }
        if (n < 0 && msys_would_block()) {
            uint64_t elapsed = msys_now_ms() - start;
            if (elapsed >= (uint64_t)timeout_ms) return -1;
            int rem = (int)((uint64_t)timeout_ms - elapsed);
            if (msys_wait_sock(s, 1, rem) <= 0) return -1;
            continue;
        }
        return -1;
    }
    return sent > (size_t)INT32_MAX ? INT32_MAX : (int)sent;
}

int32_t msys_ipc_poll_req(
    uint8_t *client_id_out, size_t cid_len,
    uint8_t *req_out, size_t req_len
) {
    if (g_listen_fd == MSYS_INVALID_SOCK) return -1;

    for (int iter = 0; iter < MSYS_IPC_MAX_CLIENTS; iter++) {
        msys_sock_t cs = accept(g_listen_fd, NULL, NULL);
        if (cs == MSYS_INVALID_SOCK) break;
        int slot = -1;
        for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
            if (!g_clients[i].active) {
                slot = i;
                break;
            }
        }
        if (slot < 0 || !msys_set_nonblock(cs)) {
            msys_closesock(cs);
            continue;
        }
        msys_tune_sock(cs);
        g_clients[slot].fd = cs;
        g_clients[slot].active = 1;
        g_clients[slot].waiting_resp = 0;
        g_clients[slot].len = 0;
    }

    for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
        MsysIpcClient *c = &g_clients[i];
        if (!c->active || c->waiting_resp) continue;

        int peer_closed = 0;
        while (c->len < MSYS_IPC_BUF_CAP) {
            size_t avail = MSYS_IPC_BUF_CAP - c->len;
#ifdef _WIN32
            int n = recv(c->fd, (char *)(c->buf + c->len), (int)avail, 0);
#else
            ssize_t n = recv(c->fd, c->buf + c->len, avail, 0);
#endif
            if (n > 0) {
                c->len += (size_t)n;
                continue;
            }
            if (n == 0) {
                peer_closed = 1;
                break;
            }
            if (msys_would_block()) break;
            if (c->len > 0) {
                peer_closed = 1;
                break;
            }
            msys_close_client(i);
            peer_closed = -1;
            break;
        }
        if (peer_closed < 0) continue;

        size_t total = 0;
        int st = msys_http_complete(c->buf, c->len, MSYS_IPC_BUF_CAP, &total, NULL);
        if (st < 0) {
            msys_close_client(i);
            continue;
        }
        if (st == 0) {
            if (peer_closed) msys_close_client(i);
            continue;
        }

        if (client_id_out && cid_len >= 4) {
            uint32_t id = (uint32_t)i;
            client_id_out[0] = (uint8_t)(id & 0xFFu);
            client_id_out[1] = (uint8_t)((id >> 8) & 0xFFu);
            client_id_out[2] = (uint8_t)((id >> 16) & 0xFFu);
            client_id_out[3] = (uint8_t)((id >> 24) & 0xFFu);
        }
        size_t copy_n = total < req_len ? total : req_len;
        if (req_out && copy_n > 0) {
            memcpy(req_out, c->buf, copy_n);
        }
        c->len = 0;
        c->waiting_resp = 1;
        return (int32_t)copy_n;
    }
    return 0;
}

int32_t msys_ipc_send_resp(int32_t client_id, const uint8_t *resp, size_t resp_len) {
    if (client_id < 0 || client_id >= MSYS_IPC_MAX_CLIENTS) return -1;
    MsysIpcClient *c = &g_clients[client_id];
    if (!c->active || c->fd == MSYS_INVALID_SOCK) return -1;
    int sent = 0;
    if (resp && resp_len > 0) {
        sent = msys_send_all(c->fd, resp, resp_len, 250u);
    }
    shutdown(c->fd, MSYS_SHUT_WR);
    msys_close_client(client_id);
    return (int32_t)sent;
}

int32_t msys_http_get_local(
    uint32_t port,
    const uint8_t *req, size_t req_len,
    uint8_t *resp_out, size_t resp_len,
    uint32_t timeout_ms
) {
    if (port == 0 || port > 65535u) return -1;
    if (!msys_net_init()) return -2;

    msys_sock_t s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == MSYS_INVALID_SOCK) return -2;
    msys_tune_sock(s);
    if (!msys_set_nonblock(s)) {
        msys_closesock(s);
        return -2;
    }

    uint64_t start = msys_now_ms();
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons((uint16_t)port);
    int cr = connect(s, (struct sockaddr *)&addr, sizeof(addr));
    if (cr != 0) {
        if (!msys_would_block()) {
            msys_closesock(s);
            return -2;
        }
        int rem = (int)timeout_ms;
        if (msys_wait_sock(s, 1, rem) <= 0) {
            msys_closesock(s);
            return -2;
        }
        int so_err = 0;
#ifdef _WIN32
        int elen = (int)sizeof(so_err);
#else
        socklen_t elen = (socklen_t)sizeof(so_err);
#endif
        if (getsockopt(s, SOL_SOCKET, SO_ERROR, (char *)&so_err, &elen) != 0 || so_err != 0) {
            msys_closesock(s);
            return -2;
        }
    }

    if (req && req_len > 0) {
        uint64_t elapsed = msys_now_ms() - start;
        uint32_t rem = elapsed < timeout_ms ? (timeout_ms - (uint32_t)elapsed) : 0u;
        if (msys_send_all(s, req, req_len, rem) < 0) {
            msys_closesock(s);
            return -3;
        }
    }

    if (!resp_out) resp_len = 0;
    size_t got = 0;
    while (got < resp_len) {
        size_t avail = resp_len - got;
        if (avail > (size_t)INT32_MAX) avail = (size_t)INT32_MAX;
#ifdef _WIN32
        int n = recv(s, (char *)(resp_out + got), (int)avail, 0);
#else
        ssize_t n = recv(s, resp_out + got, avail, 0);
#endif
        if (n > 0) {
            got += (size_t)n;
            size_t total = 0;
            int has_cl = 0;
            if (msys_http_complete(resp_out, got, resp_len, &total, &has_cl) == 1 && has_cl) {
                break;
            }
            continue;
        }
        if (n == 0) break;
        if (msys_would_block()) {
            uint64_t elapsed = msys_now_ms() - start;
            if (elapsed >= (uint64_t)timeout_ms) {
                msys_closesock(s);
                return got > 0 ? (int32_t)got : -4;
            }
            int rem = (int)((uint64_t)timeout_ms - elapsed);
            int wr = msys_wait_sock(s, 0, rem);
            if (wr <= 0) {
                msys_closesock(s);
                return got > 0 ? (int32_t)got : -4;
            }
            continue;
        }
        break;
    }

    msys_closesock(s);
    return got > (size_t)INT32_MAX ? INT32_MAX : (int32_t)got;
}

uint64_t msys_pid(void) {
#ifdef _WIN32
    return (uint64_t)GetCurrentProcessId();
#else
    return (uint64_t)getpid();
#endif
}
