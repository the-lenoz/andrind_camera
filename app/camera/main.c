#include <json-c/json.h>
#include <libavutil/base64.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "decoder.h"
#include "demuxer.h"
#include "output.h"
#include "server.h"
#include "util/log.h"
#include "util/rand.h"

static const char help[] =
    "Usage: cam [run] [OPTIONS]\n"
    "       cam list | info [--camera=ID] [--all] [--json] | devices\n"
    "  --serial=SERIAL --camera=back|front|external|ID --lens=ID\n"
    "  Creates AndroidCam when no loopback exists (sudo may be required).\n"
    "  --output=/dev/videoN --size=1920x1080 --fps=30|15-30 --high-speed\n"
    "  --focus=continuous|once|manual|fixed --distance=80cm|inf --diopters=1.25\n"
    "  --iso=200 --shutter=1/50|20ms --ev=-0.7 --ae-lock --anti-flicker=50hz\n"
    "  --wb=auto|daylight|cloudy --wb-lock --kelvin=5200 --zoom=1.5 --torch\n"
    "  --aperture=2.0 --stabilization=off|optical|video --noise=MODE --edge=MODE --tone=MODE\n"
    "  --codec=h264|h265|av1 --encoder=NAME --bitrate=16M\n"
    "  --pixel-format=yuv420p|nv12|yuyv --rotate=0|90|180|270 --mirror\n"
    "  --set=KEY=VALUE (repeatable, see cam info --all) --stats --verbose\n"
    "\nExamples:\n"
    "  cam --camera=front --stats\n"
    "  cam --camera=back --focus=manual --distance=80cm --iso=200 --shutter=1/50";

struct camera {
    struct sc_server_params params;
    struct cam_output output;
    const char *pixel_format;
    bool json;
    bool stats;
    bool received;
    atomic_bool server_error;
    atomic_bool decoder_error;
    atomic_bool protocol_error;
    atomic_bool connected;
    atomic_bool ended;

    char *payload;
};

static volatile sig_atomic_t interrupted;

static void
interrupt(int signal_number) {
    (void) signal_number;
    interrupted = 1;
}

static bool
matches(const char *key, const char *const *names) {
    for (; *names; ++names) {
        if (!strcmp(key, *names)) {
            return true;
        }
    }
    return false;
}

static bool
parse_bitrate(const char *value, uint32_t *bitrate) {
    char *end;
    unsigned long n = strtoul(value, &end, 10);
    unsigned factor = !strcmp(end, "M") ? 1000000 : !strcmp(end, "K") ? 1000 : 1;
    if (*value < '0' || *value > '9' || !n || n > INT32_MAX / factor || (factor == 1 && *end)) {
        return false;
    }
    *bitrate = n * factor;
    return true;
}

static bool
parse_args(struct camera *cam, int argc, char **argv, json_object *config) {
    static const char *const flags[] = {
        "json", "all", "verbose", "stats", "high-speed", "torch", "mirror",
        "ae-lock", "wb-lock", NULL,
    };
    static const char *const options[] = {
        "serial", "camera", "lens", "output", "size", "fps", "focus", "distance",
        "diopters", "iso", "shutter", "ev", "anti-flicker", "wb", "kelvin", "zoom",
        "aperture", "stabilization", "noise", "edge", "tone", "codec", "encoder",
        "bitrate", "pixel-format", "rotate", "set", NULL,
    };
    struct sc_server_params *params = &cam->params;
    const char *command = "run";
    int first = 1;
    if (argc > 1 && argv[1][0] != '-') {
        command = argv[first++];
    }
    bool info = !strcmp(command, "info");
    bool list = !strcmp(command, "list");
    if (info || list) {
        params->list = SC_OPTION_LIST_CAMERAS;
    } else if (strcmp(command, "run")) {
        LOGE("Unknown command: %s", command);
        return false;
    }
    json_object_object_add(config, "version", json_object_new_int(1));
    json_object_object_add(config, "command", json_object_new_string(command));
    json_object *settings = json_object_new_object();
    json_object_object_add(config, "set", settings);
    for (int i = first; i < argc; ++i) {
        char *key = argv[i];
        if (strncmp(key, "--", 2)) {
            LOGE("Expected --option=value: %s", key);
            return false;
        }
        key += 2;
        char *value = strchr(key, '=');
        if (value) {
            *value++ = '\0';
        }
        bool flag = matches(key, flags);
        if ((flag && value) || (!flag && (!matches(key, options) || !value || !*value))
                || (params->list && strcmp(key, "serial") && strcmp(key, "json")
                    && strcmp(key, "verbose") && !(info && (!strcmp(key, "all")
                        || !strcmp(key, "camera") || !strcmp(key, "lens"))))
                || (!params->list && (!strcmp(key, "json") || !strcmp(key, "all")))) {
            LOGE("Invalid option --%s for %s. Run cam --help for examples.", key, command);
            return false;
        }
        if (!strcmp(key, "set")) {
            char *raw = strchr(value, '=');
            if (!raw || raw == value || !raw[1]) {
                LOGE("Expected --set=KEY=VALUE");
                return false;
            }
            *raw++ = '\0';
            if (json_object_object_get(settings, value)) {
                LOGE("Duplicate --set=%s", value);
                return false;
            }
            json_object_object_add(settings, value, json_object_new_string(raw));
            continue;
        }
        if (json_object_object_get(config, key)) {
            LOGE("Duplicate --%s", key);
            return false;
        }
        json_object_object_add(config, key, json_object_new_string(flag ? "true" : value));
        if (!strcmp(key, "serial")) {
            params->req_serial = value;
        } else if (!strcmp(key, "output")) {
            cam->output.path = strdup(value);
            if (!cam->output.path) {
                LOG_OOM();
                return false;
            }
        } else if (!strcmp(key, "pixel-format")) {
            if (strcmp(value, "yuv420p") && strcmp(value, "nv12") && strcmp(value, "yuyv")) {
                LOGE("Unknown pixel format: %s", value);
                return false;
            }
            cam->pixel_format = value;
        } else if (!strcmp(key, "json")) {
            cam->json = true;
        } else if (!strcmp(key, "stats")) {
            cam->stats = true;
        } else if (!strcmp(key, "verbose")) {
            params->log_level = SC_LOG_LEVEL_DEBUG;
            sc_set_log_level(SC_LOG_LEVEL_DEBUG);
        } else if (!strcmp(key, "encoder")) {
            params->video_encoder = value;
        } else if (!strcmp(key, "codec")) {
            if (!strcmp(value, "h265")) {
                params->video_codec = SC_CODEC_H265;
            } else if (!strcmp(value, "av1")) {
                params->video_codec = SC_CODEC_AV1;
            } else if (strcmp(value, "h264")) {
                LOGE("Invalid codec: %s", value);
                return false;
            }
        } else if (!strcmp(key, "bitrate") && !parse_bitrate(value, &params->video_bit_rate)) {
            LOGE("Invalid bitrate: %s", value);
            return false;
        }
    }
    if (!json_object_object_get(config, "camera")) {
        json_object_object_add(config, "camera", json_object_new_string("back"));
    }
    bool iso = json_object_object_get(config, "iso");
    bool shutter = json_object_object_get(config, "shutter");
    if (json_object_object_get(config, "high-speed")
            && (!json_object_object_get(config, "fps") || !json_object_object_get(config, "size"))) {
        LOGE("--high-speed requires --size and --fps");
        return false;
    }
    if (json_object_object_get(config, "high-speed") && (iso || shutter
            || json_object_object_get(config, "focus") || json_object_object_get(config, "wb")
            || json_object_object_length(settings))) {
        LOGE("High speed capture requires automatic camera settings");
        return false;
    }
    if (iso != shutter) {
        LOGE("Manual exposure requires both --iso and --shutter");
        return false;
    }
    if (iso && (json_object_object_get(config, "ev") || json_object_object_get(config, "ae-lock")
                || json_object_object_get(config, "anti-flicker"))) {
        LOGE("Manual exposure conflicts with --ev, --ae-lock and --anti-flicker");
        return false;
    }
    json_object *focus = json_object_object_get(config, "focus");
    bool distance = json_object_object_get(config, "distance") || json_object_object_get(config, "diopters");
    if (focus && !strcmp(json_object_get_string(focus), "manual") && !distance) {
        LOGE("Manual focus requires --distance or --diopters, for example --distance=80cm");
        return false;
    }
    if (focus && strcmp(json_object_get_string(focus), "manual") && distance) {
        LOGE("Use --focus=manual with --distance or --diopters");
        return false;
    }
    if (json_object_object_get(config, "distance") && json_object_object_get(config, "diopters")) {
        LOGE("Choose either --distance or --diopters");
        return false;
    }
    const char *json = json_object_to_json_string_ext(config, JSON_C_TO_STRING_PLAIN);
    size_t size = strlen(json);
    if (size > 24000) {
        LOGE("Camera configuration is too large");
        return false;
    }
    cam->payload = malloc(AV_BASE64_SIZE(size));
    if (!cam->payload || !av_base64_encode(cam->payload, AV_BASE64_SIZE(size),
                                           (const uint8_t *) json, size)) {
        LOGE("Could not encode camera settings");
        return false;
    }
    for (char *p = cam->payload; *p; ++p) {
        if (*p == '+') {
            *p = '-';
        } else if (*p == '/') {
            *p = '_';
        }
    }
    params->camera_settings = cam->payload;
    return true;
}

static void
on_line(const char *line, void *userdata) {
    struct camera *cam = userdata;
    if (!strncmp(line, "CAM_INFO ", 9)) {
        json_object *info = json_tokener_parse(line + 9);
        if (cam->received || !info || json_object_get_int(json_object_object_get(info, "version")) != 1
                || !json_object_is_type(json_object_object_get(info, "cameras"), json_type_array)) {
            LOGE("Invalid camera response. Check that cam and cam-server are from the same build.");
            cam->protocol_error = true;
            json_object_put(info);
            return;
        }
        json_object *cameras = json_object_object_get(info, "cameras");
        for (size_t i = 0; i < json_object_array_length(cameras); ++i) {
            if (!json_object_is_type(json_object_array_get_idx(cameras, i), json_type_object)) {
                LOGE("Invalid camera entry in server response");
                cam->protocol_error = true;
                json_object_put(info);
                return;
            }
        }
        cam->received = true;
        if (cam->json) {
            puts(json_object_to_json_string_ext(info, JSON_C_TO_STRING_PLAIN));
        } else {
            for (size_t i = 0; i < json_object_array_length(cameras); ++i) {
                json_object *camera = json_object_array_get_idx(cameras, i);
                json_object_object_foreach(camera, key, value) {
                    printf("%s: %s\n", key, json_object_to_json_string_ext(value, JSON_C_TO_STRING_PLAIN));
                }
                puts("");
            }
        }
        json_object_put(info);
    } else if (!strncmp(line, "CAM_MODE ", 9)) {
        char *end;
        unsigned long fps = strtoul(line + 9, &end, 10);
        if (!fps || fps > 1000 || (*end != ' ' && *end != '\n')) {
            LOGE("Invalid video mode reported by the phone");
            cam->protocol_error = true;
            return;
        }
        cam->output.fps = fps;
        fputs(line + 9, stderr);
    } else if (!strncmp(line, "CAM_ERROR ", 10)) {
        cam->server_error = true;
        fputs(line + 10, stderr);
    } else if (!strncmp(line, "CAM_STATS ", 10)) {
        fputs(line + 10, stderr);
    } else {
        fputs(line, stderr);
    }
}

static void
connected(struct sc_server *server, void *data) {
    (void) server;
    struct camera *cam = data;
    cam->connected = true;
}

static void
ended(struct sc_server *server, void *data) {
    (void) server;
    struct camera *cam = data;
    cam->ended = true;
}

static void
demuxer_ended(struct sc_demuxer *demuxer, enum sc_demuxer_status status, void *data) {
    (void) demuxer;
    struct camera *cam = data;
    if (status == SC_DEMUXER_STATUS_DISABLED) {
        cam->server_error = true;
    }
    ended(NULL, data);
}

static void
decoder_ended(struct sc_decoder *decoder, bool success, void *data) {
    (void) decoder;
    struct camera *cam = data;
    if (!success) {
        cam->decoder_error = true;
    }
    ended(NULL, data);
}

static void
stream(struct camera *cam, struct sc_server *server) {
    static const struct sc_decoder_callbacks decoder_callbacks = {.on_ended = decoder_ended};
    static const struct sc_demuxer_callbacks demuxer_callbacks = {.on_ended = demuxer_ended};
    struct sc_decoder decoder;
    struct sc_demuxer demuxer;
    sc_tick deadline = sc_tick_now() + SC_TICK_FROM_SEC(5);
    while (!cam->output.fps && !cam->ended && !interrupted && !cam->protocol_error
            && sc_tick_now() < deadline) {
        usleep(10000);
    }
    if (!cam->output.fps || cam->protocol_error || cam->server_error || interrupted) {
        if (!interrupted && !cam->protocol_error && !cam->server_error) {
            LOGE("The phone did not report a video mode. Check cam info and try again.");
        }
        sc_server_stop(server);
        return;
    }
    if (!sc_decoder_init(&decoder, "video", NULL, false, &decoder_callbacks, cam)) {
        cam->decoder_error = true;
        sc_server_stop(server);
        return;
    }
    sc_demuxer_init(&demuxer, "video", server->video_socket, false, &demuxer_callbacks, cam);
    sc_packet_source_add_sink(&demuxer.packet_source, &decoder.packet_sink);
    sc_frame_source_add_sink(&decoder.frame_source, &cam->output.sink);
    if (!sc_decoder_start(&decoder)) {
        cam->decoder_error = true;
        sc_server_stop(server);
        sc_decoder_destroy(&decoder);
        return;
    }
    bool started = sc_demuxer_start(&demuxer);
    sc_tick last = sc_tick_now();
    unsigned decoded = 0;
    unsigned written = 0;
    sc_tick last_frame = last;
    unsigned last_written = 0;
    unsigned last_decoded = 0;
    sc_tick last_input = last;
    while (started && !interrupted && !cam->ended && !cam->output.failed
            && !cam->server_error && !cam->protocol_error) {
        usleep(20000);
        sc_tick now = sc_tick_now();
        unsigned frames = cam->output.decoded;
        unsigned sent = cam->output.written;
        if (frames != last_decoded) {
            last_input = now;
            last_decoded = frames;
        }
        if (sent != last_written) {
            last_frame = now;
            last_written = sent;
        } else if (now - last_frame >= SC_TICK_FROM_SEC(15)) {
            if (now - last_input < SC_TICK_FROM_SEC(15)) {
                LOGE("No frames written to %s for 15 seconds. Check the virtual camera and OBS.",
                     cam->output.path);
            } else {
                LOGE("No new video frames for 15 seconds. Check the phone connection and camera access.");
            }
            cam->output.failed = true;
            break;
        }
        if (cam->stats && now - last >= SC_TICK_FROM_SEC(1)) {
            double seconds = (now - last) / (double) SC_TICK_FREQ;
            LOGI("decode %.1f FPS | V4L2 %.1f FPS | dropped %u",
                 (frames - decoded) / seconds, (sent - written) / seconds,
                 atomic_load(&cam->output.dropped));
            last = now;
            decoded = frames;
            written = sent;
        }
    }
    sc_server_stop(server);
    sc_decoder_stop(&decoder);
    if (started) {
        sc_demuxer_join(&demuxer);
    }
    sc_decoder_join(&decoder);
    sc_decoder_destroy(&decoder);
}

static int
run(struct camera *cam) {
    static const struct sc_server_callbacks callbacks = {
        .on_connected = connected, .on_disconnected = ended,
        .on_connection_failed = ended, .on_line = on_line,
    };
    struct sc_server server;
    if (!sc_server_init(&server, &cam->params, &callbacks, cam)) {
        LOGE("Cannot initialize the phone connection");
        return 1;
    }
    if (!sc_server_start(&server)) {
        sc_server_destroy(&server);
        return 1;
    }
    sc_tick deadline = sc_tick_now() + SC_TICK_FROM_SEC(30);
    while (!cam->connected && !cam->ended && !interrupted && !cam->protocol_error) {
        if (sc_tick_now() >= deadline) {
            LOGE("Connection timed out. Check adb devices and unlock your phone.");
            cam->protocol_error = true;
            break;
        }
        usleep(20000);
    }
    if (cam->connected && !cam->params.list && !interrupted && !cam->protocol_error) {
        stream(cam, &server);
    } else {
        sc_server_stop(&server);
    }
    sc_server_join(&server);
    sc_server_destroy(&server);
    if (interrupted) {
        if (!cam->params.list) {
            LOGI("Camera stopped.");
        }
        return 0;
    }
    if (cam->protocol_error || cam->server_error || cam->output.failed) {
        return 1;
    }
    if (cam->params.list && cam->connected) {
        if (!cam->received) {
            LOGE("No camera information received. Check that cam-server matches this build.");
            return 1;
        }
        return 0;
    }
    if (cam->decoder_error) {
        LOGE("Video decoding failed. Try --codec=h264 or a smaller --size.");
    } else if (cam->connected && cam->output.fps) {
        LOGE("Video stream ended. Check the phone connection and restart cam.");
    }
    return 1;
}

int
main(int argc, char **argv) {
    if (argc == 2 && (!strcmp(argv[1], "--help") || !strcmp(argv[1], "-h"))) {
        puts(help);
        return 0;
    }
    if (argc == 2 && !strcmp(argv[1], "--version")) {
        puts("cam " SCRCPY_VERSION);
        return 0;
    }
    struct sc_rand random;
    sc_rand_init(&random);
    struct camera cam = {
        .params = {
            .scid = sc_rand_u32(&random) & 0x7fffffff,
            .video = true, .video_source = SC_VIDEO_SOURCE_CAMERA,
            .video_bit_rate = 16000000, .audio_codec = SC_CODEC_OPUS,
            .log_level = SC_LOG_LEVEL_INFO, .min_size_alignment = 1,
            .port_range = {27183, 27199}, .screen_off_timeout = -1,
        },
        .pixel_format = "yuv420p",
    };
    if (argc == 2 && !strcmp(argv[1], "devices")) {
        return cam_devices(&cam.output, true) ? 0 : 1;
    }
    sc_log_configure();
    signal(SIGINT, interrupt);
    signal(SIGTERM, interrupt);
    signal(SIGPIPE, SIG_IGN);
    json_object *config = json_object_new_object();
    int status = 2;
    if (!config) {
        LOG_OOM();
        return 1;
    }
    if (parse_args(&cam, argc, argv, config)) {
        status = 1;
        if (cam.params.list) {
            status = run(&cam);
        } else if ((cam.output.path || cam_devices(&cam.output, false))
                   && cam_output_init(&cam.output, cam.pixel_format)) {
            status = run(&cam);
            cam_output_destroy(&cam.output);
        }
    }
    json_object_put(config);
    free(cam.output.path);
    free(cam.payload);
    return status;
}
