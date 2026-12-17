# nuvio-libass (patched)

`composeApp/libs/nuvio-libass-release.aar` is upstream's
[NuvioMedia/nuvio-libass](https://github.com/NuvioMedia/nuvio-libass) **v0.0.18**
(`c1b2782`, the external-ASS-track API upstream NuvioMobile adopted in sync 21), rebuilt with one patch on its
`libass` submodule ([Laskco/mpvNova-libass](https://github.com/Laskco/mpvNova-libass) `6dc26f5`).
Prebuilt libass inside: `0.17.5-laskco-495db34` (6dc26f5 + the patch). The AAR's `classes.jar` is byte-identical
to upstream's v0.0.18; only the native libraries differ.

## Why

Same crash and same patch as NuvioTV (`NuvioTV/native/libass/README.md`, Sentry `TUVORA-ANDROID-TV-Z`):
Laskco `bd5e1e7` stopped draining worker log buffers around blur slicing, so a heavy blurred line right after a
parallel frame trips the `ass_msg_buffer_begin` assertion (SIGABRT). Mobile shipped v0.0.15 (`2598476`, before
`bd5e1e7`) until sync 21, when upstream moved to v0.0.16 → v0.0.17 → v0.0.18; a plain re-download would have
brought the abort to phones.

## Test

`test/run.sh <libass source>` (Mac, threads + asserts on): stock `6dc26f5` aborts, patched passes. Run at sync 21
(2026-12-17) against the patched submodule: PASS, 5 runs. `test/run-android.sh` runs it on an arm64 device.

## Rebuild the AAR

```bash
git clone https://github.com/NuvioMedia/nuvio-libass && cd nuvio-libass
git checkout v0.0.18 && git submodule update --init
git -C libass apply ../path/to/patches/0001-drain-worker-messages-before-reuse.patch
git -C libass commit -am "drain worker messages whenever the pool goes idle"
ANDROID_NDK_HOME=$ANDROID_HOME/ndk/29.0.14206865 bash scripts/libass/build-android.sh
# point src/main/cpp/CMakeLists.txt LIBASS_VERSION/LIBASS_SHA256 at build/libass-dist/*.zip,
# unzip it into build/libass-prebuilt, then:
./gradlew assembleRelease   # -> build/outputs/aar/nuvio-libass-release.aar
```

Drop this patch when upstream (Laskco / nuvio-libass) ships the fix.
