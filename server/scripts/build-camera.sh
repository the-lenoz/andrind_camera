#!/bin/bash
set -eu
root=$1
output=$2
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
platform=${CAM_ANDROID_PLATFORM:-android-36}
tools="$sdk/build-tools/${CAM_BUILD_TOOLS:-37.0.0}"
jar="$sdk/platforms/$platform/android.jar"
src="$root/server/src/main"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/gen/com/genymobile/scrcpy" "$work/classes"
cat > "$work/gen/com/genymobile/scrcpy/BuildConfig.java" <<EOF
package com.genymobile.scrcpy;
public final class BuildConfig {
    public static final String VERSION_NAME = "$3";
    public static final boolean DEBUG = false;
}
EOF
for aidl in "$src"/aidl/android/*/*.aidl; do
    "$tools/aidl" -p"$sdk/platforms/$platform/framework.aidl" -I"$src/aidl" -o"$work/gen" "$aidl"
done
javac --release 11 -cp "$jar" -sourcepath "$src/java:$work/gen" -d "$work/classes" \
    "$src/java/com/genymobile/scrcpy/CamServer.java"
jar cf "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --min-api 31 --lib "$jar" --output "$work/server.zip" "$work/classes.jar"
cp "$work/server.zip" "$output"
