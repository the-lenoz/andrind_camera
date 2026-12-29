# Set up cam on this Linux machine

Build the webcam CLI in this checkout and give me a command I can run in a terminal to use my Android phone in OBS. Use the existing source. Keep the build local to the checkout.

## Build

1. Check the Linux distribution, available tools and Android SDK. Reuse an existing SDK from `ANDROID_HOME`, `ANDROID_SDK_ROOT` or `~/Android/Sdk`. The build needs a C11 compiler, Meson, Ninja, pkg-config, Python 3, JDK 17, json-c and FFmpeg development libraries (`libavcodec` ≥ 60.3, `libavutil`, `libswscale`). The server needs Android SDK Platform 36 and Build Tools 37.0.0. Check `server/scripts/build-camera.sh` for overrides.
2. Install only missing dependencies with the local package manager or `sdkmanager` when authorized. Ask before privileged changes. If a package, SDK license or permission blocks you, name the exact dependency and give the shortest next step for this machine. Continue with any independent checks.
3. Build the camera target. Reuse `build-cam` if it is already configured for `camera_only=true`. If it belongs to another build, use a fresh directory and substitute its path below.

   ```sh
   meson setup build-cam -Dcamera_only=true --buildtype=release
   meson compile -C build-cam
   meson test -C build-cam --print-errorlogs
   ```

   Skip the setup command for an existing compatible build. Check that the executable and server both exist. Use the matching server explicitly, even if another version is installed.

## Check the phone and virtual camera

1. Run `adb devices`, `modinfo v4l2loopback` and `build-cam/app/camera/cam devices`. An empty loopback list is normal before the first stream. If ADB cannot access USB or its local socket from a sandbox, request access for the check before concluding that the phone is missing.
2. With one authorized Android 12+ phone, run the commands below. If several phones are available, ask which to use and add `--serial=SERIAL` to each command. For an unauthorized phone, ask me to approve USB debugging on its screen. If no phone is available, finish the build and give me the command to run after connecting one.

   ```sh
   CAM_SERVER_PATH="$PWD/build-cam/cam-server" build-cam/app/camera/cam list
   CAM_SERVER_PATH="$PWD/build-cam/cam-server" build-cam/app/camera/cam info --camera=back --json
   ```

3. Use my preferred camera and settings if supplied. Otherwise start with the rear camera and automatic settings. Use a listed camera ID if the rear camera is unavailable. Check any requested size, frame rate or manual controls against `info`. For multiple loopbacks, prefer AndroidCam or ask which output to use.
4. If the phone is ready, ask before starting a short capture. Explain that `cam` can create AndroidCam and request sudo to load the module. Run as the current user. Wait for `Ready`, record the actual device path and stop your test with SIGINT. If the stream fails, use the error to diagnose the problem. Keep any existing camera sessions intact.

## Report

Give me one copyable command with the actual paths, selected camera and any required flags. State which checks passed, what remains unverified and which V4L2 device to choose in OBS if known. A successful build alone does not establish that the camera works. Keep the answer short.
