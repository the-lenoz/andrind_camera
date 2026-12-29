#include "output.h"

#include <errno.h>
#include <fcntl.h>
#include <glob.h>
#include <linux/videodev2.h>
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include "util/log.h"

static bool
is_loopback(int fd, struct v4l2_capability *cap) {
    return !ioctl(fd, VIDIOC_QUERYCAP, cap)
        && !strncmp((char *) cap->driver, "v4l2 loopback", sizeof(cap->driver));
}

bool
cam_devices(struct cam_output *out, bool list) {
    glob_t paths = {0};
    int status = glob("/dev/video[0-9]*", 0, NULL, &paths);
    if (status && status != GLOB_NOMATCH) {
        LOGE("Cannot enumerate video devices in /dev");
        globfree(&paths);
        return false;
    }
    unsigned count = 0;
    char *preferred = NULL;
    for (size_t i = 0; i < paths.gl_pathc; ++i) {
        const char *path = paths.gl_pathv[i];
        int fd = open(path, O_RDWR | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) {
            if (list) {
                LOGW("%s: %s", path, strerror(errno));
            }
            continue;
        }
        struct v4l2_capability caps;
        if (is_loopback(fd, &caps)) {
            ++count;
            if (list) {
                struct v4l2_format fmt = {.type = V4L2_BUF_TYPE_VIDEO_OUTPUT};
                struct v4l2_streamparm rate = {.type = V4L2_BUF_TYPE_VIDEO_OUTPUT};
                printf("%s", path);
                printf(" %s %s", caps.card,
                       caps.device_caps & V4L2_CAP_VIDEO_OUTPUT ? "output" : "capture");
                if (!ioctl(fd, VIDIOC_G_FMT, &fmt)) {
                    printf(" %ux%u %.4s", fmt.fmt.pix.width, fmt.fmt.pix.height,
                           (char *) &fmt.fmt.pix.pixelformat);
                }
                if (!ioctl(fd, VIDIOC_G_PARM, &rate)) {
                    struct v4l2_fract t = rate.parm.output.timeperframe;
                    if (t.numerator) {
                        printf(" %.2f fps", (double) t.denominator / t.numerator);
                    }
                }
                puts("");
            } else {
                if (count == 1) {
                    out->path = strdup(path);
                }
                if (!preferred && !strcmp((char *) caps.card, "AndroidCam")) {
                    preferred = strdup(path);
                }
            }
        }
        close(fd);
    }
    globfree(&paths);
    if (!count) {
        if (!list) {
            return cam_create_loopback(out);
        }
        LOGE("No accessible V4L2 loopback. Run cam to create AndroidCam.");
    } else if (preferred) {
        free(out->path);
        out->path = preferred;
    } else if (!list && count > 1) {
        LOGE("Multiple loopbacks. Run cam devices and select --output=/dev/videoN");
        free(out->path);
        out->path = NULL;
    }
    return list ? count > 0 : out->path != NULL;
}

static bool
configure(struct cam_output *out, int width, int height) {
    struct v4l2_format fmt = {
        .type = V4L2_BUF_TYPE_VIDEO_OUTPUT,
        .fmt.pix = {
            .width = width, .height = height, .pixelformat = out->format,
            .field = V4L2_FIELD_NONE,
        },
    };
    struct v4l2_pix_format *pix = &fmt.fmt.pix;
    if (ioctl(out->fd, VIDIOC_S_FMT, &fmt)) {
        int error = errno;
        LOGE("%s: cannot set %dx%d %.4s: %s", out->path, width, height,
             (char *) &out->format, strerror(error));
        if (error == EBUSY) {
            LOGE("Close the OBS source or other app using this camera, then retry.");
        }
        if (!ioctl(out->fd, VIDIOC_G_FMT, &fmt)) {
            LOGE("Current format: %ux%u %.4s", pix->width, pix->height, (char *) &pix->pixelformat);
        }
        return false;
    }
    if (pix->width != (unsigned) width || pix->height != (unsigned) height
            || pix->pixelformat != out->format) {
        LOGE("%s returned %ux%u %.4s", out->path, pix->width, pix->height,
             (char *) &pix->pixelformat);
        return false;
    }
    struct v4l2_streamparm rate = {
        .type = V4L2_BUF_TYPE_VIDEO_OUTPUT,
        .parm.output.timeperframe = {1, out->fps},
    };
    if (ioctl(out->fd, VIDIOC_S_PARM, &rate)) {
        LOGE("%s: cannot set FPS: %s", out->path, strerror(errno));
        return false;
    }
    struct v4l2_fract t = rate.parm.output.timeperframe;
    if (!t.numerator || (uint64_t) t.numerator * out->fps != t.denominator) {
        LOGE("Requested %u FPS, device returned %u/%u", out->fps,
             t.denominator, t.numerator);
        return false;
    }
    bool packed = out->format == V4L2_PIX_FMT_YUYV;
    unsigned minimum = packed ? 2 * width : width;
    unsigned stride = pix->bytesperline ? pix->bytesperline : minimum;
    size_t required = (size_t) stride * height;
    if (!packed) {
        required += required / 2;
    }
    if (stride < minimum || stride % 2 || required > pix->sizeimage
            || pix->sizeimage > 256 * 1024 * 1024) {
        LOGE("Invalid V4L2 stride or buffer size");
        return false;
    }
    out->width = width;
    out->height = height;
    out->stride = stride;
    out->size = pix->sizeimage;
    out->data = av_mallocz(out->size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!out->data) {
        LOG_OOM();
        return false;
    }
    return true;
}

bool
cam_convert_frame(struct cam_output *out, const AVFrame *frame) {
    int w = out->width;
    int h = out->height;
    if (frame->width != w || frame->height != h) {
        LOGE("Camera sent %dx%d instead of %dx%d. Try a smaller --size.",
             frame->width, frame->height, w, h);
        return false;
    }
    int stride = out->stride;
    uint8_t *planes[4] = {out->data};
    int lines[4] = {stride};
    enum AVPixelFormat format = AV_PIX_FMT_YUYV422;
    if (out->format != V4L2_PIX_FMT_YUYV) {
        planes[1] = planes[0] + (size_t) stride * h;
        lines[1] = stride;
        format = AV_PIX_FMT_NV12;
        if (out->format == V4L2_PIX_FMT_YUV420) {
            format = AV_PIX_FMT_YUV420P;
            lines[1] = lines[2] = stride / 2;
            planes[2] = planes[1] + (size_t) lines[1] * (h / 2);
        }
    }
    // YUVJ is the same memory layout as YUV, with implicit full range.
    // Pass the range explicitly so swscale never sees deprecated formats.
    enum AVPixelFormat input = frame->format;
    switch (input) {
        case AV_PIX_FMT_YUVJ420P: input = AV_PIX_FMT_YUV420P; break;
        case AV_PIX_FMT_YUVJ422P: input = AV_PIX_FMT_YUV422P; break;
        case AV_PIX_FMT_YUVJ444P: input = AV_PIX_FMT_YUV444P; break;
        case AV_PIX_FMT_YUVJ440P: input = AV_PIX_FMT_YUV440P; break;
        case AV_PIX_FMT_YUVJ411P: input = AV_PIX_FMT_YUV411P; break;
        default: break;
    }
    bool full = input != frame->format || frame->color_range == AVCOL_RANGE_JPEG;
    if (format == input && !full) {
        av_image_copy(planes, lines, (const uint8_t **) frame->data,
                      frame->linesize, format, w, h);
        return true;
    }
#if LIBSWSCALE_VERSION_MAJOR >= 9
    if (!out->converter) {
        out->converter = sws_alloc_context();
        if (!out->converter) {
            LOG_OOM();
            return false;
        }
    }
    AVFrame source = *frame;
    source.format = input;
    source.color_range = full ? AVCOL_RANGE_JPEG : AVCOL_RANGE_MPEG;
    AVFrame target = {
        .format = format, .width = w, .height = h,
        .color_range = AVCOL_RANGE_MPEG, .colorspace = frame->colorspace,
        .color_primaries = frame->color_primaries, .color_trc = frame->color_trc,
        .chroma_location = frame->chroma_location,
    };
    memcpy(target.data, planes, sizeof(planes));
    memcpy(target.linesize, lines, sizeof(lines));
    int result = sws_scale_frame(out->converter, &target, &source);
#else
    // Older swscale requires an initialized context and can skip range
    // conversion on unscaled 4:2:0 copies. Handle these copies explicitly.
    bool remap = full && input == AV_PIX_FMT_YUV420P && format != AV_PIX_FMT_YUYV422;
    out->converter = sws_getCachedContext(out->converter, w, h, input, w, h,
                                          format, SWS_BILINEAR, NULL, NULL, NULL);
    if (!out->converter) {
        LOGE("Cannot initialize the video converter");
        return false;
    }
    const int *coeff = sws_getCoefficients(frame->colorspace == AVCOL_SPC_BT709
                                          ? SWS_CS_ITU709 : SWS_CS_ITU601);
    int result = sws_setColorspaceDetails(out->converter, coeff, full, coeff, remap,
                                          0, 1 << 16, 1 << 16);
    if (result >= 0) {
        result = sws_scale(out->converter, (const uint8_t **) frame->data,
                           frame->linesize, 0, h, planes, lines);
        if (result >= 0 && result != h) {
            result = AVERROR_INVALIDDATA;
        }
    }
    if (result >= 0 && remap) {
        for (int plane = 0; planes[plane]; ++plane) {
            int rows = plane ? h / 2 : h;
            int cols = plane && format == AV_PIX_FMT_YUV420P ? w / 2 : w;
            int range = plane ? 224 : 219;
            for (int y = 0; y < rows; ++y) {
                uint8_t *row = planes[plane] + y * lines[plane];
                for (int x = 0; x < cols; ++x) {
                    row[x] = 16 + (row[x] * range + 127) / 255;
                }
            }
        }
    }
#endif
    if (result < 0) {
        LOGE("Cannot convert %s to %s: %s", av_get_pix_fmt_name(input),
             av_get_pix_fmt_name(format), av_err2str(result));
        return false;
    }
    return true;
}

static int
write_frames(void *data) {
    struct cam_output *out = data;
    AVFrame *frame = av_frame_alloc();
    if (!frame) {
        LOG_OOM();
        out->failed = true;
        return 1;
    }
    for (;;) {
        sc_mutex_lock(&out->mutex);
        while (!out->stopped && !sc_frame_buffer_has_frame(&out->buffer)) {
            sc_cond_wait(&out->cond, &out->mutex);
        }
        if (out->stopped) {
            sc_mutex_unlock(&out->mutex);
            break;
        }
        sc_frame_buffer_consume(&out->buffer, frame);
        sc_mutex_unlock(&out->mutex);
        if (!cam_convert_frame(out, frame)) {
            out->failed = true;
            break;
        }
        av_frame_unref(frame);
        ssize_t n = write(out->fd, out->data, out->size);
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) {
            ++out->dropped;
            continue;
        }
        if (n != (ssize_t) out->size) {
            if (n < 0) {
                LOGE("Cannot write to %s: %s", out->path, strerror(errno));
            } else {
                LOGE("%s accepted only %zd of %zu bytes", out->path, n, out->size);
            }
            out->failed = true;
            break;
        }
        if (!out->written++) {
            LOGI("Ready: %s %dx%d %.4s %u FPS", out->path, out->width,
                 out->height, (char *) &out->format, out->fps);
        }
    }
    av_frame_free(&frame);
    return 0;
}

static bool
open_sink(struct sc_frame_sink *sink, const AVCodecContext *ctx,
          const struct sc_stream_session *session) {
    struct cam_output *out = container_of(sink, struct cam_output, sink);
    (void) ctx;
    int w = session->video.width;
    int h = session->video.height;
    if (!out->fps || w <= 0 || h <= 0 || w % 2 || h % 2 || w > 16384 || h > 16384) {
        LOGE("Invalid video mode: %dx%d at %u FPS", w, h, out->fps);
        out->failed = true;
        return false;
    }
    if (!configure(out, w, h)) {
        out->failed = true;
        return false;
    }
    out->stopped = false;
    if (!sc_thread_create(&out->worker, write_frames, "cam-v4l2", out)) {
        out->failed = true;
        return false;
    }
    return true;
}

static enum sc_sink_result
check_session(struct sc_frame_sink *sink, const struct sc_stream_session *session) {
    struct cam_output *out = container_of(sink, struct cam_output, sink);
    if (session->video.width != (unsigned) out->width || session->video.height != (unsigned) out->height) {
        LOGE("Video size changed to %ux%u", session->video.width, session->video.height);
        out->failed = true;
        return SC_SINK_KO;
    }
    return SC_SINK_OK;
}

static enum sc_sink_result
push_frame(struct sc_frame_sink *sink, const AVFrame *frame) {
    struct cam_output *out = container_of(sink, struct cam_output, sink);
    sc_mutex_lock(&out->mutex);
    ++out->decoded;
    if (sc_frame_buffer_has_frame(&out->buffer)) {
        ++out->dropped;
    }
    bool ok = !out->failed && sc_frame_buffer_push(&out->buffer, frame);
    sc_cond_signal(&out->cond);
    sc_mutex_unlock(&out->mutex);
    return ok ? SC_SINK_OK : SC_SINK_KO;
}

static void
close_sink(struct sc_frame_sink *sink) {
    struct cam_output *out = container_of(sink, struct cam_output, sink);
    sc_mutex_lock(&out->mutex);
    out->stopped = true;
    sc_cond_signal(&out->cond);
    sc_mutex_unlock(&out->mutex);
    sc_thread_join(&out->worker, NULL);
}

bool
cam_output_init(struct cam_output *out, const char *format) {
    static const struct sc_frame_sink_ops ops = {
        .open = open_sink, .push = push_frame, .close = close_sink,
        .push_session = check_session,
    };
    out->sink.ops = &ops;
    if (!strcmp(format, "yuv420p")) {
        out->format = V4L2_PIX_FMT_YUV420;
    } else if (!strcmp(format, "nv12")) {
        out->format = V4L2_PIX_FMT_NV12;
    } else if (!strcmp(format, "yuyv")) {
        out->format = V4L2_PIX_FMT_YUYV;
    } else {
        LOGE("Unknown pixel format: %s", format);
        return false;
    }
    out->fd = open(out->path, O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (out->fd < 0 && errno == ENOENT) {
        if (!cam_create_loopback(out)) {
            return false;
        }
        out->fd = open(out->path, O_RDWR | O_NONBLOCK | O_CLOEXEC);
    }
    if (out->fd < 0) {
        int error = errno;
        LOGE("Cannot open %s: %s", out->path, strerror(error));
        if (error == EACCES) {
            LOGE("Check your read and write permissions for the camera device.");
        }
        return false;
    }
    struct v4l2_capability caps;
    if (!is_loopback(out->fd, &caps)) {
        LOGE("%s is not a virtual camera. Use cam devices to find a loopback.", out->path);
        goto error;
    }
    if (!sc_mutex_init(&out->mutex)) {
        LOGE("Cannot initialize the video output lock");
        goto error;
    }
    if (!sc_cond_init(&out->cond)) {
        LOGE("Cannot initialize the video output queue");
        sc_mutex_destroy(&out->mutex);
        goto error;
    }
    if (!sc_frame_buffer_init(&out->buffer)) {
        sc_cond_destroy(&out->cond);
        sc_mutex_destroy(&out->mutex);
        goto error;
    }
    return true;
error:
    close(out->fd);
    return false;
}

void
cam_output_destroy(struct cam_output *out) {
    sc_frame_buffer_destroy(&out->buffer);
    sc_cond_destroy(&out->cond);
    sc_mutex_destroy(&out->mutex);
    sws_freeContext(out->converter);
    av_free(out->data);
    close(out->fd);
}
