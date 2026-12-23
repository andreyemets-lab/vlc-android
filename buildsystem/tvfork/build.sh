#!/bin/bash
# Builds the APK of the TVs on this computer, without GitHub Actions. It needs Linux: Docker, WSL or Ubuntu, see TV-FORK.md
#
#   ./buildsystem/tvfork/build.sh [number of the build] [folder for the APK]
#
# The first time it downloads the Android SDK and NDK to $ANDROID_HOME, and Google asks to accept their licenses.
set -euo pipefail

SDK_TOOLS=14742923
NDK=27.2.12479018
BUILD_TOOLS=36.0.0

number="${1:-$(date +%y%m%d)}"
[[ "$number" =~ ^[0-9A-Za-z._-]+$ ]] || { echo "The number of the build can't be '$number'" >&2; exit 1; }
if [ $# -gt 1 ]; then mkdir -p "$2"; out="$(cd "$2" && pwd)"; fi
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
out="${out:-$PWD/out}"
# The names of the files and the texts are in UTF-8, which isn't the default of a container
export LC_ALL=C.UTF-8

missing=()
for tool in git curl unzip tar sha256sum; do command -v "$tool" > /dev/null || missing+=("$tool"); done
if [ -z "${JAVA_HOME:-}" ]; then
  for jdk in /usr/lib/jvm/*21*; do if [ -x "$jdk/bin/javac" ]; then export JAVA_HOME="$jdk"; break; fi; done
fi
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
version="$({ "$java" -XshowSettings:properties -version 2>&1 || true; } | sed -n 's/.*java\.specification\.version = //p')"
[ "$version" = 21 ] || missing+=("JDK 21")
if [ ${#missing[@]} -gt 0 ]; then
  printf 'Missing: %s\n' "${missing[@]}" >&2
  echo "On Ubuntu: sudo apt install git curl unzip openjdk-21-jdk-headless" >&2
  exit 1
fi

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$sdkmanager" ]; then
  echo "== Tools of the Android SDK, in $ANDROID_HOME"
  tmp="$(mktemp -d)"
  curl -fL --progress-bar -o "$tmp/tools.zip" "https://dl.google.com/android/repository/commandlinetools-linux-${SDK_TOOLS}_latest.zip"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -rf "$tmp"
fi
echo "== Licenses of the Android SDK"
"$sdkmanager" --licenses
echo "== Android SDK and NDK"
"$sdkmanager" "platforms;android-36" "build-tools;$BUILD_TOOLS" "ndk;$NDK"

export ANDROID_SDK="$ANDROID_HOME" ANDROID_NDK="$ANDROID_HOME/ndk/$NDK"
# The libVLC patches are applied with git am
export GIT_COMMITTER_NAME="APK build" GIT_COMMITTER_EMAIL="apk-build@users.noreply.github.com"
export GIT_AUTHOR_NAME="$GIT_COMMITTER_NAME" GIT_AUTHOR_EMAIL="$GIT_COMMITTER_EMAIL"

# The same steps as in .github/workflows/apk.yml
echo "== Sources of VLC"
./buildsystem/compile.sh --init
./buildsystem/compile-remoteaccess.sh --download

echo "== APK"
rm -rf application/app/build/outputs/apk/release
./gradlew :application:app:assembleRelease -PtvApk "-PtvBuild=$number" --console=plain

apk="$out/my-player-$number.apk"
mkdir -p "$out"
"$ANDROID_HOME/build-tools/$BUILD_TOOLS/apksigner" sign \
  --ks buildsystem/tvfork/debug.keystore --ks-key-alias androiddebugkey --ks-pass pass:android \
  --out "$apk" application/app/build/outputs/apk/release/*.apk
"$ANDROID_HOME/build-tools/$BUILD_TOOLS/apksigner" verify --print-certs "$apk"

# See application/app/build.gradle.kts: libVLC has the name of this player, and uses application/decoder
for abi in armeabi-v7a arm64-v8a; do
  lib="$(mktemp)"
  unzip -p "$apk" "lib/$abi/libvlc.so" > "$lib"
  for name in "Player/1.0" "libtvcodec.so"; do
    grep -aq "$name" "$lib" || { echo "libvlc.so of $abi doesn't have $name" >&2; rm -f "$lib"; exit 1; }
  done
  rm -f "$lib"
done

rm -f "$apk.idsig"
echo "== Ready: $apk"
if command -v wslpath > /dev/null; then echo "   In Windows: $(wslpath -w "$apk")"; fi
