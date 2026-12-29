# Build cam from source

On Ubuntu 24.04, install the build dependencies and ADB.

```sh
sudo apt install build-essential pkg-config meson ninja-build python3 openjdk-17-jdk adb \
    libavcodec-dev libavutil-dev libswscale-dev libjson-c-dev
```

On other distributions, use the equivalent packages with `libavcodec` 60.3 or later. To stream video, install `v4l2loopback` for your running kernel.

Use [Android SDK Command-line Tools](https://developer.android.com/tools/sdkmanager) to install Platform 36 and Build Tools 37.0.0. Set `ANDROID_HOME` to the SDK directory if it is outside `~/Android/Sdk`.

From the repository root, run

```sh
sdkmanager "platforms;android-36" "build-tools;37.0.0"
meson setup build-cam -Dcamera_only=true --buildtype=release --prefix="$HOME/.local"
meson compile -C build-cam
meson test -C build-cam --print-errorlogs
```

Run directly from the build directory with the matching Android server.

```sh
CAM_SERVER_PATH="$PWD/build-cam/cam-server" build-cam/app/camera/cam --camera=back --stats
```

To install the CLI in `~/.local/bin` and the server in `~/.local/share/cam`, run `meson install -C build-cam`. Add `~/.local/bin` to your `PATH` to use `cam` from any directory.

[Back to cam](../README.md)
