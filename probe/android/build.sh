#!/bin/sh
# Builds the feasibility probe: out/probe.jar (for app_process as shell or root) and out/probe.apk (an ordinary app).
set -eu
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:?run through mise}
bt=$sdk/build-tools/37.0.0
jar=$sdk/platforms/android-37.2/android.jar
rm -rf out && mkdir -p out/classes
javac -nowarn --release 17 -cp "$jar" -d out/classes $(find src -name '*.java')
"$bt/d8" --min-api 31 --lib "$jar" --output out/probe.jar $(find out/classes -name '*.class')
"$bt/aapt2" link -I "$jar" --manifest AndroidManifest.xml -o out/unsigned.apk
(cd out && unzip -q -o probe.jar classes.dex && zip -q unsigned.apk classes.dex)
"$bt/zipalign" -f 4 out/unsigned.apk out/aligned.apk
ks=out/debug.keystore
keytool -genkeypair -keystore "$ks" -storepass android -keypass android -alias probe -keyalg RSA -keysize 2048 \
    -validity 3650 -dname CN=bt-handoff-probe >/dev/null 2>&1
"$bt/apksigner" sign --ks "$ks" --ks-pass pass:android --out out/probe.apk out/aligned.apk
echo "built out/probe.jar out/probe.apk"
