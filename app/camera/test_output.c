#include "output.h"

#include <assert.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>
#include <string.h>
#include <unistd.h>

static void
test_format(unsigned format, int stride) {
    struct cam_output out = {
        .width = 16, .height = 8, .stride = stride,
        .format = format, .size = stride * 8 * (format == V4L2_PIX_FMT_YUYV ? 2 : 1)
                                + (format == V4L2_PIX_FMT_YUYV ? 0 : stride * 4),
    };
    out.data = av_mallocz(out.size + AV_INPUT_BUFFER_PADDING_SIZE);
    AVFrame *frame = av_frame_alloc();
    frame->width = 16;
    frame->height = 8;
    frame->format = AV_PIX_FMT_YUV420P;
    assert(!av_frame_get_buffer(frame, 64));
    for (unsigned i = 0; i < 3; ++i) {
        memset(frame->data[i], 32 + 64 * i, frame->linesize[i] * (i ? 4 : 8));
    }
    assert(cam_convert_frame(&out, frame));
    assert(out.data[0] == 32 && out.data[stride] == 32);
    if (format == V4L2_PIX_FMT_YUYV) {
        assert(out.data[1] == 96 && out.data[2] == 32 && out.data[3] == 160);
    } else {
        assert(out.data[stride * 8] == 96);
        assert(out.data[stride * 8 + (format == V4L2_PIX_FMT_NV12 ? 1 : stride * 2)] == 160);
    }
    frame->format = AV_PIX_FMT_YUVJ420P;
    memset(frame->data[0], 0, frame->linesize[0] * 8);
    memset(frame->data[0] + frame->linesize[0] * 4, 255, frame->linesize[0] * 4);
    for (int i = 0; i < 10; ++i) {
        assert(cam_convert_frame(&out, frame));
        assert(out.data[0] == 16 && out.data[stride * 4] == 235);
    }
    frame->format = AV_PIX_FMT_YUV420P;
    frame->color_range = AVCOL_RANGE_JPEG;
    assert(cam_convert_frame(&out, frame));
    assert(out.data[0] == 16 && out.data[stride * 4] == 235);
    frame->color_range = AVCOL_RANGE_MPEG;
    assert(cam_convert_frame(&out, frame));
    assert(out.data[0] == 0 && out.data[stride * 4] == 255);
    frame->width = 12;
    assert(!cam_convert_frame(&out, frame));
    av_frame_free(&frame);
    sws_freeContext(out.converter);
    av_free(out.data);
}

int
main(void) {
    test_format(V4L2_PIX_FMT_YUV420, 32);
    test_format(V4L2_PIX_FMT_NV12, 32);
    test_format(V4L2_PIX_FMT_YUYV, 64);
    return 0;
}
