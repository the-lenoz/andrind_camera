project('scrcpy', 'c',
        version: '5.2',
        meson_version: '>= 0.49',
        default_options: [
            'c_std=c11',
            'warning_level=2',
            'b_ndebug=if-release',
        ])

add_project_arguments('-Wmissing-prototypes', language: 'c')

if get_option('compile_app')
    if get_option('camera_only')
        add_project_arguments('-D_GNU_SOURCE', language: 'c')
        subdir('app/camera')
    else
        subdir('app')
    endif
endif

if get_option('compile_server')
    if get_option('camera_only')
        custom_target('cam-server', output: 'cam-server', build_by_default: true,
                      build_always_stale: true, install: true, install_dir: 'share/cam',
                      command: [find_program('server/scripts/build-camera.sh'),
                                meson.current_source_dir(), '@OUTPUT@', meson.project_version()])
    else
        subdir('server')
    endif
endif
