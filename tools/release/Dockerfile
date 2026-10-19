# SPDX-License-Identifier: AGPL-3.0-or-later
#
# The release build environment (M1 1.26-01). Not built or run when it was written; see docs/release/reproducible-build.md.
FROM eclipse-temurin:24-jdk

ARG SDK_TOOLS=11076708
ENV ANDROID_HOME=/opt/android-sdk
ENV GRADLE_OPTS="-Dorg.gradle.workers.max=2 -Dorg.gradle.parallel=false"

RUN apt-get update && apt-get install -y --no-install-recommends curl unzip git cmake ninja-build ca-certificates python3 \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p $ANDROID_HOME/cmdline-tools \
    && curl -fsSL https://dl.google.com/android/repository/commandlinetools-linux-${SDK_TOOLS}_latest.zip -o /tmp/tools.zip \
    && unzip -q /tmp/tools.zip -d $ANDROID_HOME/cmdline-tools && mv $ANDROID_HOME/cmdline-tools/cmdline-tools $ANDROID_HOME/cmdline-tools/latest \
    && rm /tmp/tools.zip

# The platform, build-tools and NDK the project pins (build-logic/AndroidConfig and ADR-0013).
RUN yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null \
    && $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;28.2.13676358" "cmake;3.31.6"

WORKDIR /src
