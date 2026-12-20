#!/usr/bin/env bash
# Install the toolchain needed to build both Android APKs without Android Studio.
# Usage: scripts/setup-build-env.sh [install-dir]   (default: $HOME/.family-monitor-tools)
# Requires: curl, unzip, tar, java 17 not required beforehand (JDK 17 is downloaded).
set -euo pipefail

TOOLS_DIR="${1:-$HOME/.family-monitor-tools}"
JDK_DIR="$TOOLS_DIR/jdk17"
GRADLE_DIR="$TOOLS_DIR/gradle-8.9"
SDK_DIR="$TOOLS_DIR/android-sdk"
mkdir -p "$TOOLS_DIR" "$SDK_DIR/cmdline-tools"

if [ ! -x "$JDK_DIR/bin/java" ]; then
  echo "Downloading JDK 17..."
  curl -fsSL "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse" -o "$TOOLS_DIR/jdk17.tar.gz"
  mkdir -p "$JDK_DIR"
  tar -xzf "$TOOLS_DIR/jdk17.tar.gz" -C "$JDK_DIR" --strip-components=1
  rm -f "$TOOLS_DIR/jdk17.tar.gz"
fi

if [ ! -x "$GRADLE_DIR/bin/gradle" ]; then
  echo "Downloading Gradle 8.9..."
  curl -fsSL "https://services.gradle.org/distributions/gradle-8.9-bin.zip" -o "$TOOLS_DIR/gradle.zip"
  unzip -q -o "$TOOLS_DIR/gradle.zip" -d "$TOOLS_DIR"
  rm -f "$TOOLS_DIR/gradle.zip"
fi

if [ ! -d "$SDK_DIR/platforms/android-35" ]; then
  echo "Downloading Android command-line tools..."
  curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o "$TOOLS_DIR/cmdline-tools.zip"
  rm -rf "$SDK_DIR/cmdline-tools/latest"
  mkdir -p "$SDK_DIR/cmdline-tools/latest"
  unzip -q -o "$TOOLS_DIR/cmdline-tools.zip" -d "$SDK_DIR/cmdline-tools/latest"
  # The archive contains a top-level cmdline-tools directory.
  if [ -d "$SDK_DIR/cmdline-tools/latest/cmdline-tools" ]; then
    mv "$SDK_DIR/cmdline-tools/latest/cmdline-tools/"* "$SDK_DIR/cmdline-tools/latest/"
    rmdir "$SDK_DIR/cmdline-tools/latest/cmdline-tools"
  fi
  rm -f "$TOOLS_DIR/cmdline-tools.zip"
fi

export JAVA_HOME="$JDK_DIR"
export ANDROID_HOME="$SDK_DIR"
export PATH="$JAVA_HOME/bin:$PATH"
SDKMANAGER="$SDK_DIR/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$SDKMANAGER" ]; then
  echo "sdkmanager not found at $SDKMANAGER" >&2
  exit 1
fi
yes | "$SDKMANAGER" --sdk_root="$SDK_DIR" --licenses >/dev/null || true
"$SDKMANAGER" --sdk_root="$SDK_DIR" "platform-tools" "platforms;android-35" "build-tools;35.0.0"

cat <<EOF

Toolchain ready. Run these exports before Gradle commands:

  export JAVA_HOME="$JDK_DIR"
  export ANDROID_HOME="$SDK_DIR"
  export PATH="\$JAVA_HOME/bin:\$PATH"

EOF
