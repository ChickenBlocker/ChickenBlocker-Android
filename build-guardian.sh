#!/usr/bin/env bash

set -euo pipefail

PROJECT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$PROJECT_DIR/.env"
APP_DIR="$PROJECT_DIR/guardian"
BUILD_DIR="$PROJECT_DIR/build/guardian"
PACKAGE_PATH="io/github/chickenblocker/guardian"

if [[ ! -f "$ENV_FILE" ]]; then
    printf 'Missing %s. Configure it from .env.example first.\n' "$ENV_FILE" >&2
    exit 1
fi

set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a

required_vars=(JAVA_HOME ANDROID_PLATFORM_JAR AAPT2 D8 ZIPALIGN APKSIGNER)
for name in "${required_vars[@]}"; do
    if [[ -z "${!name:-}" ]]; then
        printf 'Missing required variable %s in %s\n' "$name" "$ENV_FILE" >&2
        exit 1
    fi
done

JAVAC="$JAVA_HOME/bin/javac"
JAR="$JAVA_HOME/bin/jar"

rm -rf -- "$BUILD_DIR"
mkdir -p "$BUILD_DIR/compiled" "$BUILD_DIR/generated" "$BUILD_DIR/classes" "$BUILD_DIR/dex"

"$AAPT2" compile --dir "$APP_DIR/res" -o "$BUILD_DIR/compiled/resources.zip"
"$AAPT2" link \
    -o "$BUILD_DIR/unsigned.apk" \
    -I "$ANDROID_PLATFORM_JAR" \
    --manifest "$APP_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/generated" \
    --min-sdk-version 28 \
    --target-sdk-version 36 \
    --version-code 1 \
    --version-name 0.1.0-canary \
    "$BUILD_DIR/compiled/resources.zip"

"$JAVAC" \
    --release 17 \
    -Xlint:deprecation \
    -classpath "$ANDROID_PLATFORM_JAR" \
    -d "$BUILD_DIR/classes" \
    "$BUILD_DIR/generated/$PACKAGE_PATH/R.java" \
    "$APP_DIR/src/$PACKAGE_PATH"/*.java

"$JAR" cf "$BUILD_DIR/classes.jar" -C "$BUILD_DIR/classes" .
"$D8" \
    --lib "$ANDROID_PLATFORM_JAR" \
    --min-api 28 \
    --output "$BUILD_DIR/dex" \
    "$BUILD_DIR/classes.jar"
"$JAR" uf "$BUILD_DIR/unsigned.apk" -C "$BUILD_DIR/dex" classes.dex

"$ZIPALIGN" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

KEYSTORE="$PROJECT_DIR/debug.keystore"
if [[ ! -f "$KEYSTORE" ]]; then
    printf 'Missing %s; build ChickenBlocker once to generate the development key.\n' "$KEYSTORE" >&2
    exit 1
fi

OUTPUT_APK="$BUILD_DIR/chickenblocker-guardian-canary-debug.apk"
"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias androiddebugkey \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$OUTPUT_APK" \
    "$BUILD_DIR/aligned.apk"
"$APKSIGNER" verify --verbose "$OUTPUT_APK"

printf 'Built %s\n' "$OUTPUT_APK"
