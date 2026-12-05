#!/usr/bin/env bash
# Builds two small but REAL app bundles with the Android SDK tools - aapt2 (protobuf manifest), javac + d8 (dex)
# and bundletool (bundle + manifest dump) - so check_aab.py's own protobuf and dex readers are checked against real
# tool output, not only against the synthetic fixtures of test_check_aab.py. CI only (qa-gates-selftest.yml).
#
#   release.aab      what a clean release looks like: versionCode 2100001, not debuggable, allowed permissions only
#   testsession.aab  a deliberately bad build: debuggable, AD_ID permission, the XR_TEST_SESSION marker in its dex
#
# Needs: BT (build-tools dir with aapt2 and d8), ANDROID_JAR (a platform android.jar), BUNDLETOOL (bundletool jar).
set -euo pipefail
OUT=${1:?usage: make_real_bundles.sh OUT_DIR}
: "${BT:?set BT to an Android build-tools directory}" "${ANDROID_JAR:?set ANDROID_JAR}" "${BUNDLETOOL:?set BUNDLETOOL}"
mkdir -p "$OUT"
cd "$OUT"

make_bundle() {
  local name=$1 code=$2 debuggable=$3 marker=$4 extra_perm=$5
  rm -rf "$name" && mkdir -p "$name/src/com/xrero/office" "$name/classes" "$name/dex" "$name/base/manifest" "$name/base/dex"
  cat > "$name/AndroidManifest.xml" <<EOF
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.xrero.office"
    android:versionCode="$code" android:versionName="21.0">
  <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="36"/>
  <uses-permission android:name="android.permission.INTERNET"/>
  <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
  $extra_perm
  <application android:label="Xrero Office" android:debuggable="$debuggable"/>
</manifest>
EOF
  cat > "$name/src/com/xrero/office/Probe.java" <<EOF
package com.xrero.office;
public final class Probe {
    public static String id() { return "xrero-office-probe:$marker"; }
}
EOF
  javac --release 11 -d "$name/classes" "$name/src/com/xrero/office/Probe.java"
  "$BT/d8" --release --min-api 29 --output "$name/dex" $(find "$name/classes" -name '*.class')
  "$BT/aapt2" link --proto-format -o "$name/base.apk" -I "$ANDROID_JAR" --manifest "$name/AndroidManifest.xml"
  (cd "$name" && rm -rf apk && mkdir apk && cd apk && unzip -q ../base.apk)
  cp "$name/apk/AndroidManifest.xml" "$name/base/manifest/AndroidManifest.xml"
  if [ -f "$name/apk/resources.pb" ]; then cp "$name/apk/resources.pb" "$name/base/resources.pb"; fi
  cp "$name/dex/classes.dex" "$name/base/dex/classes.dex"
  (cd "$name/base" && rm -f ../base.zip && zip -q -r ../base.zip .)
  java -jar "$BUNDLETOOL" build-bundle --modules="$name/base.zip" --output="$name.aab" --overwrite
  java -jar "$BUNDLETOOL" dump manifest --bundle="$name.aab" > "$name.manifest.xml"
  echo "built $OUT/$name.aab ($(stat -c %s "$name.aab") bytes)"
}

make_bundle release 2100001 false clean-release ''
make_bundle testsession 2100002 true XR_TEST_SESSION \
  '<uses-permission android:name="com.google.android.gms.permission.AD_ID"/>'
