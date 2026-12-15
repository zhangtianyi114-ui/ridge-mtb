#!/bin/bash
# This script writes solely to the private, disposable handset test directory.
set -Eeuo pipefail
umask 077
lab=${1:?temporary test directory}
[[ "$lab" == /tmp/ridge-handset.???????? && -O "$lab" && ! -L "$lab" && -s "$lab/root.pem" && -s "$lab/port" ]]
cd "$(dirname "$0")/../.."
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
mkdir -p "$lab/android/app/src/main"
cp -r build.gradle settings.gradle gradle gradle.properties gradlew "$lab/android/"
cp -r app/{build.gradle,libs} "$lab/android/app/"
rsync -a --delete app/src/main/ "$lab/android/app/src/main/"
cd "$lab/android"
# The inspector APK has no launcher icon, no maps key, a different database
# sandbox, no location permission and can only use the local TLS fixture.
sed -i "s/applicationId 'cn.ridge.mtb'/applicationId 'cn.ridge.mtb.lab'/;s/targetSdk 36/targetSdk 36\n        ndk { abiFilters 'arm64-v8a' }/" app/build.gradle
main=app/src/main
mkdir -p "$main/res/raw"
cp "$lab/root.pem" "$main/res/raw/qa_root.pem"
cp "$OLDPWD/tools/handset/Inspector.kt.in" "$main/java/cn/ridge/mtb/Inspector.kt"
cat >"$main/res/xml/qa_network.xml" <<'XML'
<network-security-config>
    <base-config cleartextTrafficPermitted="false"><trust-anchors><certificates src="@raw/qa_root"/></trust-anchors></base-config>
</network-security-config>
XML
sed -i 's#<application android:name=#<instrumentation android:name="cn.ridge.mtb.Inspector" android:targetPackage="cn.ridge.mtb.lab"/>\n    <application android:networkSecurityConfig="@xml/qa_network" android:name=#; /android.intent.category.LAUNCHER/d; /android.permission.ACCESS_FINE_LOCATION/d; /android.permission.ACCESS_COARSE_LOCATION/d' "$main/AndroidManifest.xml"
sed -i 's/>RIDGE<\//>RIDGE QA<\//' "$main/res/values/design.xml"
find "$main/java" -name '*.kt' -exec sed -i 's#https://trails.maplezhang.top#https://127.0.0.1:38475#g' {} +
# Routing belongs to the network transport only. Validate the real
# published URL from the QA server without ever opening the download.
wire="$main/java/cn/ridge/mtb/ControlWire.kt"
sed -i 's#url=="$host/releases/#url=="https://trails.maplezhang.top/releases/#' "$wire"
[[ $(grep -rF 'https://trails.maplezhang.top' "$main/java" |wc -l) == 1 ]]
grep -qF 'url=="https://trails.maplezhang.top/releases/ridge-$code.apk"' "$wire"
./gradlew --offline --max-workers=2 :app:assemblePreview
apk=app/build/outputs/apk/preview/app-preview.apk
tools=$(find "$ANDROID_HOME/build-tools/" -maxdepth 1 -type d -name '3*' | sort -V|tail -1)
"$tools/aapt" dump badging "$apk"|grep "^package: name='cn.ridge.mtb.lab'"
"$tools/apksigner" verify "$apk"
