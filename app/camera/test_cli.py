#!/usr/bin/env python3
"""Exercise the CLI and the ADB launch protocol without a connected phone."""
import base64
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path


def fake_adb():
    args = sys.argv[1:]
    if args[0] == "devices":
        print("List of devices attached")
        state = os.getenv("CAM_STATE", "device")
        if state == "missing":
            return
        print(f"test {state} product:fake model:fake device:fake transport_id:1")
        if os.getenv("CAM_TWO_DEVICES"):
            print("other device product:fake model:fake device:fake transport_id:2")
    elif args[0] == "start-server":
        return
    elif "push" in args:
        assert args[-1] == "/data/local/tmp/cam-server.jar"
    elif "shell" in args:
        assert "com.genymobile.scrcpy.CamServer" in args
        assert "audio=false" in args and "control=false" in args
        data = next(arg[4:] for arg in args if arg.startswith("cam="))
        config = json.loads(base64.urlsafe_b64decode(data))
        assert config["version"] == 1
        if os.getenv("CAM_RESPONSE"):
            print(os.environ["CAM_RESPONSE"])
            return
        print("ADB diagnostics")
        print("CAM_INFO " + json.dumps({"version": 1, "cameras": [{"id": config["camera"]}]}))
    else:
        raise AssertionError(args)


def run_tests(binary):
    with tempfile.TemporaryDirectory() as work:
        server = Path(work) / "cam-server"
        server.touch()
        env = dict(os.environ, ADB=str(Path(__file__).resolve()), CAM_SERVER_PATH=str(server))
        env.pop("ANDROID_SERIAL", None)

        def run(*args, expected=0):
            proc = subprocess.run([binary, *args], env=env, capture_output=True, text=True, timeout=5)
            assert proc.returncode == expected, (args, proc)
            return proc

        for args in [
            ["--iso=100"], ["--shutter=1/50"], ["--iso=100", "--shutter=1/50", "--ev=0"],
            ["--camera=0", "--camera=1"], ["--distance=1m", "--diopters=1"],
            ["--set=foo"], ["--set=foo=1", "--set=foo=2"], ["--bitrate=0"],
            ["--high-speed", "--fps=120", "--size=1920x1080", "--focus=manual", "--distance=1m"],
            ["--focus=manual"], ["--focus=continuous", "--distance=2m"],
            ["--pixel-format=invalid"], ["--unknown"], ["list", "--fps=30"], ["--stats=true"],
        ]:
            run(*args, expected=2)
        result = run("info", "--camera=front", "--json", "--all")
        assert json.loads(result.stdout)["cameras"] == [{"id": "front"}]
        assert "ADB diagnostics" in result.stderr
        assert "id:" in run("list").stdout
        for state, hint in [("missing", "USB debugging"), ("unauthorized", "Unlock your phone")]:
            env["CAM_STATE"] = state
            assert hint in run("list", expected=1).stderr
        del env["CAM_STATE"]
        for response in ["CAM_INFO {}", 'CAM_INFO {"version":1,"cameras":[null]}',
                         "CAM_ERROR Camera is busy", "no response"]:
            env["CAM_RESPONSE"] = response
            assert not run("info", "--json", expected=1).stdout
        del env["CAM_RESPONSE"]
        env["CAM_TWO_DEVICES"] = "1"
        assert "--serial=SERIAL" in run("list", expected=1).stderr
        run("list", "--serial=test")


if __name__ == "__main__":
    if len(sys.argv) == 2 and sys.argv[1].endswith("/cam"):
        run_tests(sys.argv[1])
    else:
        fake_adb()
