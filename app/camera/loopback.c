#include "output.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

#include "util/log.h"
#include "util/process.h"

// Public /dev/v4l2loopback ABI, v4l2loopback.h (0.15).
// The driver header is usually only installed with the DKMS sources.
struct loopback_config {
    int32_t output_nr;
    int32_t unused;
    char card_label[32];
    uint32_t min_width, max_width, min_height, max_height;
    int32_t max_buffers, max_openers, debug, announce_all_caps;
};

#define LOOPBACK_ADD _IOW('~', 1, struct loopback_config)
#define CONTROL_PATH "/dev/v4l2loopback"

static bool
load_module(unsigned number) {
    char target[32];
    snprintf(target, sizeof(target), "video_nr=%u", number);
    const char *args[] = {
        "/usr/bin/sudo", "--", "/sbin/modprobe", "v4l2loopback",
        "devices=1", target, "card_label=AndroidCam", "exclusive_caps=1", NULL,
    };
    if (!isatty(STDIN_FILENO)) {
        args[1] = "-n";
    }
    LOGI("Loading v4l2loopback for /dev/video%u (AndroidCam)", number);
    sc_pid pid;
    if (sc_process_execute(args + (geteuid() == 0 ? 2 : 0), &pid, 0)
            != SC_PROCESS_SUCCESS || sc_process_wait(pid, true)) {
        LOGE("Cannot load v4l2loopback. Check the kernel module and sudo permissions.");
        return false;
    }
    return true;
}

static bool
add_device(unsigned number) {
    int fd = open(CONTROL_PATH, O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        int error = errno;
        LOGE("Cannot open %s: %s", CONTROL_PATH, strerror(error));
        if (error == EACCES) {
            LOGE("Use cam devices to find an existing camera or request write access to %s.", CONTROL_PATH);
        }
        return false;
    }
    struct loopback_config config = {
        .output_nr = number, .unused = -1, .card_label = "AndroidCam",
        .announce_all_caps = 0,
    };
    int result = ioctl(fd, LOOPBACK_ADD, &config);
    int error = errno;
    close(fd);
    if (result >= 0 && (unsigned) result != number) {
        LOGE("Driver created /dev/video%d instead of /dev/video%u", result, number);
        return false;
    }
    if (result < 0 && error != EEXIST) {
        LOGE("Cannot create /dev/video%u: %s", number, strerror(error));
        return false;
    }
    return true;
}

static bool
wait_for_node(const char *path) {
    for (unsigned attempt = 0; attempt < 100; ++attempt) {
        if (!access(path, R_OK | W_OK)) {
            return true;
        }
        usleep(20000);
    }
    return false;
}

bool
cam_create_loopback(struct cam_output *out) {
    unsigned number = 10;
    if (out->path) {
        const char prefix[] = "/dev/video";
        if (strncmp(out->path, prefix, sizeof(prefix) - 1)) {
            LOGE("Cannot create %s. Expected /dev/videoN", out->path);
            return false;
        }
        const char *digits = out->path + sizeof(prefix) - 1;
        if (!*digits || strspn(digits, "0123456789") != strlen(digits)
                || (*digits == '0' && digits[1])) {
            LOGE("Invalid V4L2 device number: %s", digits);
            return false;
        }
        unsigned long parsed = strtoul(digits, NULL, 10);
        if (parsed > INT_MAX) {
            LOGE("Invalid V4L2 device number: %s", digits);
            return false;
        }
        number = parsed;
    } else {
        for (; number < 256; ++number) {
            char path[32];
            snprintf(path, sizeof(path), "/dev/video%u", number);
            struct stat st;
            if (lstat(path, &st) && errno == ENOENT) {
                out->path = strdup(path);
                break;
            }
        }
        if (!out->path) {
            LOGE("No free V4L2 device number");
            return false;
        }
    }

    struct stat st;
    if (!lstat(out->path, &st)) {
        LOGE("%s already exists. Choose a free number or run cam devices.", out->path);
        return false;
    }
    if (errno != ENOENT) {
        LOGE("Cannot check %s: %s", out->path, strerror(errno));
        return false;
    }
    if (access("/sys/module/v4l2loopback", F_OK) && access(CONTROL_PATH, F_OK)) {
        if (!load_module(number)) {
            return false;
        }
        if (wait_for_node(out->path)) {
            return true;
        }
        if (!lstat(out->path, &st)) {
            LOGE("Check read and write permissions for %s", out->path);
            return false;
        }
    }
    if (!add_device(number)) {
        return false;
    }
    if (!wait_for_node(out->path)) {
        LOGE("Check device creation and permissions for %s", out->path);
        return false;
    }
    LOGI("Created %s (AndroidCam)", out->path);
    return true;
}
