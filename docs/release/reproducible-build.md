# Reproducible build

> M1 1.26-01 (spike S16). **Written, not run.** There is no container runtime on the machine this milestone was built on, so
> nothing below has been executed. The Dockerfile and the F-Droid recipe are the starting point for the person who has one.

## What is fixed

- JDK 24 (Temurin), the Gradle wrapper version, AGP / Kotlin / KSP / Metro as pinned in `gradle/libs.versions.toml`, NDK 28.2 and
  the SDK build-tools named in `build-logic`.
- Native sources are git submodules pinned to a commit (`third_party/`); no timestamps or build paths are embedded
  (`-ffile-prefix-map`), and MuPDF's reproducible-PDF option is on.
- R8 output can depend on the core count, so the container is started with a fixed `--cpus` and `org.gradle.workers.max=2`.

## What is known not to be reproducible yet

- **ONNX Runtime** is a prebuilt Maven library today (`onnxruntime-android`). F-Droid builds from source, and a from-source ORT
  build for the three ABIs has not been made. This is the blocker for an F-Droid listing, not a detail.
- `assets/dexopt/baseline.prof`: whether it is byte-identical across machines is the open question of S16; it is checked below.
- The APK signature differs by definition; compare the unsigned APKs.

## Check

```bash
docker build -t openscanner-release tools/release
for run in 1 2; do
  docker run --rm --cpus=4 -v "$PWD":/src -w /src openscanner-release \
    ./gradlew --no-daemon :app:assembleFossRelease
  mkdir -p out/$run && cp app/build/outputs/apk/foss/release/*-unsigned.apk out/$run/
  ./gradlew --stop; git clean -xfdq app/build
done
diffoscope out/1/app-foss-arm64-v8a-release-unsigned.apk out/2/app-foss-arm64-v8a-release-unsigned.apk
```

Two clean builds must give identical files. Any difference is a finding to fix before F-Droid, starting with `baseline.prof`.
