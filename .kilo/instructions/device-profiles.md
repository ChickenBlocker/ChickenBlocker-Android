# Device Build Profiles

Use the connected device model from `adb devices -l` to select the build profile before every install.

- Unihertz Jelly Max (`model:Jelly_Max`, normally serial `JELLYMAX00000858`) uses the regular rules profile. Build it with `./build.sh`.
- Google Pixel 8a (`model:Pixel_8a`, normally serial `41061JEKB14497`) uses the always-blocked profile. Build it with `BLOCK_CONFIG=.block-config.always-blocked.json ./build.sh`.
- Xiaomi Redmi 6 (`model:Redmi_6`, device `cereus`, normally serial `4bb79b537d25`) uses the always-blocked profile. Build it with `BLOCK_CONFIG=.block-config.always-blocked.json ./build.sh`.

Always rebuild immediately before installing when switching devices. `build/chickenblocker-debug.apk` does not identify which private profile produced it, so never reuse it across devices without rebuilding.

`adb install -r` preserves the app's stored rule assignments. Embedded profile defaults do not replace rule sets already stored on the device. When converting an existing installation to a different profile, reset ChickenBlocker app data after installing, launch it once to initialize the selected profile, then restore and verify its Accessibility service. A data reset also clears temporary access and pause state.

After installation, verify the expected rule names and timing in the app, confirm the Accessibility service is enabled and bound with no crashed service, and launch a representative blocked package to prove enforcement.

During interactive ADB testing, record the device's current screen sleep/lock setting, temporarily keep the screen awake so UI tests are not interrupted, and restore the original setting after testing even when a test fails.

Keep these device-specific deployment details in Kilo instructions rather than the public README.
