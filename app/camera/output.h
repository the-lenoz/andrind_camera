#ifndef CAM_OUTPUT_H
#define CAM_OUTPUT_H

#include "frame_buffer.h"
#include "trait/frame_sink.h"
#include "util/thread.h"

struct cam_output {
    struct sc_frame_sink sink;
    char *path;
    unsigned format;
    atomic_uint fps;
    int fd;
    struct sc_frame_buffer buffer;
    sc_mutex mutex;
    sc_cond cond;
    sc_thread worker;
    bool stopped;
    atomic_bool failed;
    atomic_uint decoded;
    atomic_uint written;
    atomic_uint dropped;
    int width;
    int height;
    int stride;
    size_t size;
    struct SwsContext *converter;
    uint8_t *data;
};

bool
cam_devices(struct cam_output *out, bool list);

bool
cam_create_loopback(struct cam_output *out);

bool
cam_output_init(struct cam_output *out, const char *format);

void
cam_output_destroy(struct cam_output *out);

bool
cam_convert_frame(struct cam_output *out, const AVFrame *frame);

#endif
