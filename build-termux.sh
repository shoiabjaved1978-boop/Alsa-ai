#!/data/data/com.termux/files/usr/bin/bash
# Run inside the ElsaAI folder:  bash build-termux.sh
set -e
cd "$(dirname "$0")"
pkg update -y
pkg install -y openjdk-17 aapt2 unzip wget

export ANDROID_HOME="$HOME/android-sdk"
SDKM="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [ ! -f "$SDKM" ]; then
  # If this link stops working, take the new one from developer.android.com/studio
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  wget -O "$HOME/cmdtools.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q -o "$HOME/cmdtools.zip" -d "$ANDROID_HOME/cmdline-tools"
  mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm "$HOME/cmdtools.zip"
fi
yes | sh "$SDKM" --licenses >/dev/null || true
sh "$SDKM" "platforms;android-35" "build-tools;35.0.0"

mkdir -p "$HOME/.gradle"
grep -qs aapt2FromMavenOverride "$HOME/.gradle/gradle.properties" ||
  echo "android.aapt2FromMavenOverride=$PREFIX/bin/aapt2" >> "$HOME/.gradle/gradle.properties"
echo "sdk.dir=$ANDROID_HOME" > local.properties

sh gradlew assembleDebug

APK=app/build/outputs/apk/debug/app-debug.apk
if cp "$APK" "$HOME/storage/downloads/elsa.apk" 2>/dev/null; then
  echo "Done: Downloads/elsa.apk"
else
  echo "Done: $PWD/$APK (run termux-setup-storage to copy it to Downloads)"
fi
