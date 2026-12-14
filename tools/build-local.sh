#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${SDK_DEPS:?path to aapt2, android.jar, r8.jar, ecj.jar and apksig.jar}"
: "${COMMONMARK_JAR:?path to commonmark-0.24.0.jar}"
: "${NOTIFY_KEYSTORE:?path to PKCS12 signing key}"
: "${NOTIFY_STOREPASS_FILE:?path to signing password file}"
code="${1:?versionCode}" name="${2:?versionName}"
dst="out/v$name"; mkdir -p "$dst/classes" "$dst/dex" "$dst/release"
d="$SDK_DEPS"
: "${OKHTTP_RUNTIME_DIR:?directory with okhttp, okio-jvm and Kotlin runtime JARs}"
shopt -s nullglob
httpdeps=("$OKHTTP_RUNTIME_DIR"/*.jar)
(( ${#httpdeps[@]} > 0 )) || { echo "Missing OkHttp runtime JARs" >&2; exit 2; }
app_cp="$COMMONMARK_JAR"
for jar in "${httpdeps[@]}"; do app_cp="$app_cp:$jar"; done
"$d/aapt2" compile --dir app/src/main/res -o "$dst/res.zip"
"$d/aapt2" link -I "$d/android.jar" --manifest app/src/main/AndroidManifest.xml --java "$dst" \
  --min-sdk-version 26 --target-sdk-version 35 --version-code "$code" --version-name "$name" \
  -o "$dst/unsigned.apk" "$dst/res.zip"
mapfile -d '' srcs < <(find app/src/main/java "$dst/com" -name '*.java' -print0)
python3 - "$d/android.jar" "$dst/android-api.jar" <<'ZIP'
import sys,zipfile
with zipfile.ZipFile(sys.argv[1]) as src,zipfile.ZipFile(sys.argv[2],'w',zipfile.ZIP_DEFLATED) as out:
    for name in src.namelist():
        if name.endswith('.class') and name.startswith(('android/','dalvik/','org/json/','com/android/')):
            out.writestr(name,src.read(name))
ZIP
java -jar "$d/ecj.jar" -proc:none -nowarn -11 -cp "$dst/android-api.jar:$app_cp" -d "$dst/classes" "${srcs[@]}"
mapfile -d '' classes < <(find "$dst/classes" -name '*.class' -print0)
java -cp "$d/r8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$d/android.jar" --output "$dst/dex" "${classes[@]}" "$COMMONMARK_JAR" "${httpdeps[@]}"
apk="$PWD/$dst/unsigned.apk"
(cd "$dst/dex"; zip -q -j "$apk" classes.dex)
java -cp "$d/apksig.jar" tools/SignApk.java "$dst/unsigned.apk" "$dst/release/notify.apk" "$NOTIFY_KEYSTORE" "$NOTIFY_STOREPASS_FILE"
python3 - "$dst" "$code" "$name" <<'PY'
import hashlib,json,pathlib,sys
path=pathlib.Path(sys.argv[1])/'release'
apk=path/'notify.apk'
meta=dict(versionCode=int(sys.argv[2]),versionName=sys.argv[3],tag='v'+sys.argv[3],sha256=hashlib.sha256(apk.read_bytes()).hexdigest())
(path/'version.json').write_text(json.dumps(meta,indent=2)+'\n')
PY
"$d/aapt2" dump badging "$dst/release/notify.apk" | grep -E '^(package|sdkVersion|targetSdkVersion|launchable-activity):'
