if host_machine.system() != 'linux' or not get_option('v4l2')
    error('cam requires Linux with V4L2')
endif
conf = configuration_data()
conf.set('CAMERA_ONLY', true)
conf.set('HAVE_V4L2', true)
conf.set_quoted('SCRCPY_VERSION', meson.project_version())
conf.set_quoted('PREFIX', get_option('prefix'))
conf.set('HAVE_SOCK_CLOEXEC', true)
foreach f : ['strdup', 'asprintf', 'vasprintf', 'nrand48', 'jrand48', 'reallocarray']
    conf.set('HAVE_' + f.underscorify().to_upper(), true)
endforeach
configure_file(configuration: conf, output: 'config.h')

sources = [
    'main.c', 'output.c', 'loopback.c', 'platform.c',
    '../src/adb/adb.c', '../src/adb/adb_device.c',
    '../src/adb/adb_parser.c', '../src/adb/adb_tunnel.c',
    '../src/decoder.c', '../src/demuxer.c', '../src/frame_buffer.c',
    '../src/hwdec.c', '../src/packet_merger.c', '../src/server.c',
    '../src/sys/unix/file.c', '../src/sys/unix/process.c',
    '../src/trait/frame_source.c', '../src/trait/packet_source.c',
    '../src/util/env.c', '../src/util/file.c', '../src/util/intr.c',
    '../src/util/memory.c', '../src/util/net.c', '../src/util/net_intr.c',
    '../src/util/process.c', '../src/util/process_intr.c', '../src/util/rand.c',
    '../src/util/str.c', '../src/util/strbuf.c', '../src/util/term.c',
    '../src/util/tick.c', '../src/util/timeout.c',
]
deps = [dependency('threads'), dependency('libavcodec', version: '>=60.3'),
        dependency('libavutil'), dependency('libswscale'), dependency('json-c')]
cam = executable('cam', sources, include_directories: include_directories('../src'),
                 dependencies: deps, install: true)
test('cam-help', cam, args: ['--help'])
if get_option('compile_server')
    units = custom_target('cam-units', output: 'units.stamp', build_by_default: true,
        command: [find_program('javac'), '-d', meson.current_build_dir(),
                  files('../../server/src/main/java/com/genymobile/scrcpy/video/CameraUnits.java'),
                  files('CameraUnitsTest.java')], capture: true)
    test('cam-units', find_program('java'), args: [
        '-ea', '-cp', meson.current_build_dir(), 'com.genymobile.scrcpy.video.CameraUnitsTest'
    ], depends: units)
endif
test('cam-cli', find_program('python3'), args: [files('test_cli.py'), cam])
output_test = executable('cam-output-test', 'test_output.c', 'output.c', 'loopback.c', 'platform.c',
                         '../src/sys/unix/process.c', '../src/util/process.c',
                         '../src/frame_buffer.c', '../src/util/tick.c',
                         include_directories: include_directories('../src'),
                         dependencies: deps, c_args: ['-UNDEBUG'])
test('cam-output', output_test)
