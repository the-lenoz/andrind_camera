![cam sends video from Android to Linux over ADB and V4L2](assets/cam.svg)

# cam

Use your Android phone as a webcam in OBS on Linux. Set focus, ISO and shutter speed from the terminal.

```sh
cam --camera=back --size=1920x1080 --fps=30 \
    --focus=manual --distance=80cm --iso=200 --shutter=1/50 \
    --wb=daylight --stats
```

[Русский](README.ru.md) · [Camera controls](#camera-controls) · [Build from source](doc/build-cam.md)

## Setup with an agent

Connect your Android 12+ phone and allow USB debugging. Start your preferred agent in the repository root and give it [doc/setup.md](doc/setup.md) as the task. It needs access to a local terminal to build and test `cam`, check the phone and return a command for your setup.

Run the returned command in a terminal and leave it running. When you see `Ready`, add **Video Capture Device (V4L2)** in OBS and select the printed device. Ctrl+C stops the stream.

If there is no loopback device, `cam` creates **AndroidCam** at the first free number from `/dev/video10`. Loading `v4l2loopback` may prompt for a sudo password.

## Camera controls

Run `cam info --camera=back` to see which sizes, frame rates, lenses and controls your phone reports. For less common settings, look up a key with `cam info --all` and pass it as `--set=KEY=VALUE`. Both `list` and `info` accept `--json`.

| What you want | Options |
| --- | --- |
| Keep a moving subject sharp | `--focus=continuous` |
| Focus once and hold | `--focus=once` |
| Focus on a fixed spot | `--focus=manual --distance=80cm` or `--diopters=1.25` |
| Set exposure by hand | `--iso=200 --shutter=1/50 --fps=30` |
| Adjust automatic exposure | `--ev=-0.7 --anti-flicker=50hz` |
| Lock exposure and white balance after they settle | `--ae-lock --wb-lock` |
| Choose a white balance preset | `--wb=daylight` |
| Change the framing | `--zoom=1.5 --rotate=90 --mirror` |

For manual exposure, set both ISO and shutter speed. At 30 fps the exposure must fit within 33.3 ms. For manual focus, `80cm` corresponds to 1.25 diopters on a calibrated lens. If the phone reports an uncalibrated lens, use `--diopters` to set the focus on its native scale.

The phone can round or ignore a setting. Run with `--stats` to see the ISO, shutter speed and focus reported by Camera2, along with frame rates and dropped frames. Restart `cam` to change settings.

Use `cam list` to find camera IDs and `cam devices` to find existing loopbacks. If you have several phones or outputs, pass `--serial=SERIAL` or `--output=/dev/videoN`.

## How it works

The phone captures video with Camera2 and encodes it with MediaCodec. The Linux client receives the stream over ADB, decodes it with FFmpeg and writes raw frames to V4L2. By default, the phone sends H.264 at 16 Mbit/s and OBS receives YUV420P. Use `--codec` to change the transport codec and `--pixel-format` to change what OBS receives.

This fork of [scrcpy](https://github.com/Genymobile/scrcpy) uses its Android server, ADB transport and video decoder. The `cam` build is video-only and runs without a preview window. See [SCRCPY.md](SCRCPY.md) for the original project.

Licensed under [Apache 2.0](LICENSE). Original work by Genymobile and Romain Vimont.
