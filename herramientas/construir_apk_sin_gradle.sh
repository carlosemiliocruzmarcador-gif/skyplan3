#!/usr/bin/env bash
# Construye el APK del sabor «fly» SIN Gradle (así se generó SkyPlan-fly.apk de prueba).
# La vía normal es Gradle (INSTALAR.md). Úsalo solo si Gradle no te funciona.
# Requisitos (Ubuntu/Debian): sudo apt install aapt apksigner zipalign dalvik-exchange openjdk-21-jdk-headless
# Descargas necesarias antes:
#   ANDROID_JAR : android.jar de una plataforma (API 33+)           p. ej. /ruta/android.jar
#   KOTLIN19    : compilador Kotlin 1.9.24 (su stdlib es compatible con dx; la 2.x usa invokedynamic)
#   OSMDROID    : código de osmdroid (carpeta que contiene osmdroid-android/)
# Uso: ANDROID_JAR=... KOTLIN19=... OSMDROID=... ./herramientas/construir_apk_sin_gradle.sh
set -euo pipefail
: "${ANDROID_JAR:?}"; : "${KOTLIN19:?}"; : "${OSMDROID:?}"
P="$(cd "$(dirname "$0")/.." && pwd)"; W="${W:-/tmp/apkbuild}"; DX=/usr/lib/android-sdk/build-tools/debian/dx
rm -rf "$W"; mkdir -p "$W"/{gen,res_app,res_osm,classes_osm,classes_kt,dexout}
cp -r "$P"/app/src/main/res/* "$W/res_app/"; cp -r "$OSMDROID"/osmdroid-android/src/main/res/* "$W/res_osm/"

# Manifest sin placeholders de AGP: nombres completos, package=applicationId, minSdk 26 (necesario para dx + stdlib)
python3 - "$P" "$W" <<'PY'
import sys; P,W=sys.argv[1:3]
s=open(f'{P}/app/src/main/AndroidManifest.xml').read()
s=s.replace('<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n    xmlns:tools="http://schemas.android.com/tools">',
 '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n    xmlns:tools="http://schemas.android.com/tools"\n    package="app.skyplan.fly" android:versionCode="1" android:versionName="0.1.0">\n    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34" />')
for a,b in [('".SkyPlanApp"','"app.skyplan.SkyPlanApp"'),('".ui.MainActivity"','"app.skyplan.ui.MainActivity"'),('".ui.FlightActivity"','"app.skyplan.ui.FlightActivity"'),('${djiAppKey}','none')]: s=s.replace(a,b)
open(f'{W}/AndroidManifest.xml','w').write(s)
PY
cd "$W"
aapt package -f -m -J gen -M AndroidManifest.xml -S res_app -S res_osm --auto-add-overlay --extra-packages org.osmdroid.library -I "$ANDROID_JAR" -F base.apk
find "$OSMDROID"/osmdroid-android/src/main/java gen -name '*.java' > osm_src.txt
javac -nowarn -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -encoding UTF-8 -d classes_osm @osm_src.txt
"$KOTLIN19"/bin/kotlinc -no-jdk -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -Xno-call-assertions -Xno-param-assertions \
  -cp "$ANDROID_JAR:$KOTLIN19/lib/kotlin-stdlib.jar:classes_osm" \
  $(find "$P"/core/src/main "$P"/wpml/src/main "$P"/app/src/main "$P"/app/src/fly -name '*.kt') -d classes_kt
mkdir stdlib_x && (cd stdlib_x && unzip -q "$KOTLIN19"/lib/kotlin-stdlib.jar 'kotlin/*' && rm -rf kotlin/streams)
"$DX" --dex --multi-dex --min-sdk-version=26 --output=dexout classes_kt classes_osm stdlib_x
cp dexout/classes.dex . && aapt add base.apk classes.dex >/dev/null
zipalign -f -p 4 base.apk aligned.apk
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias skyplan -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=SkyPlan Debug" >/dev/null 2>&1
apksigner sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --ks-key-alias skyplan --min-sdk-version 26 --out SkyPlan-fly.apk aligned.apk
apksigner verify --min-sdk-version 26 SkyPlan-fly.apk && echo "OK: $W/SkyPlan-fly.apk"
