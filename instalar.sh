#!/usr/bin/env bash
# SkyPlan — instalador para Linux/macOS: compila el APK, lo instala por USB y abre la app.
# Uso:  ./instalar.sh [fly|msdk5|msdk4] [--check]
#   fly    (por defecto) Mavic 3 / Air 3S / Mini 5 Pro por KMZ + simulador. Sin SDK de DJI.
#   msdk5  Mini 4 Pro (RC-N2) / Mavic 3 Enterprise.   Requiere DJI_APP_KEY_V5 en ~/.gradle/gradle.properties
#   msdk4  Mavic 2 Enterprise / Air 2S.               Requiere DJI_APP_KEY_V4 en ~/.gradle/gradle.properties
#   --check  solo verifica los requisitos, sin compilar.
set -u
cd "$(dirname "$0")"

SABOR="fly"; CHECK=0
for a in "$@"; do case "$a" in --check) CHECK=1;; fly|msdk5|msdk4) SABOR="$a";; *) echo "Opción desconocida: $a"; exit 2;; esac; done
case "$SABOR" in fly) TASK="Fly";; msdk5) TASK="Msdk5";; msdk4) TASK="Msdk4";; esac
PKG="app.skyplan.$SABOR"

ok()   { printf '  \033[32m✔\033[0m %s\n' "$1"; }
fail() { printf '  \033[31m✘\033[0m %s\n' "$1"; }
die()  { fail "$1"; [ -n "${2:-}" ] && printf '    → %s\n' "$2"; exit 1; }

echo "== SkyPlan · sabor: $SABOR =="

# 1) Java 17+
if command -v java >/dev/null 2>&1; then
  JV=$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+)[."].*/\1/')
  [ "${JV:-0}" -ge 17 ] 2>/dev/null && ok "Java $JV" || die "Java $JV es demasiado antiguo" "Instala JDK 17 o superior (https://adoptium.net)"
else die "No se encontró Java" "Instala JDK 17 o superior (https://adoptium.net)"; fi

# 2) Android SDK
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then for c in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do [ -d "$c" ] && SDK="$c" && break; done; fi
[ -n "$SDK" ] && [ -d "$SDK" ] && ok "Android SDK: $SDK" \
  || die "No se encontró el Android SDK" "Instala Android Studio (https://developer.android.com/studio) y ábrelo una vez, o define ANDROID_HOME"
if [ ! -f local.properties ]; then echo "sdk.dir=$SDK" > local.properties; ok "local.properties creado"; fi

# 3) Licencias del SDK (necesarias para que Gradle descargue plataformas)
SDKMGR="$SDK/cmdline-tools/latest/bin/sdkmanager"
[ -x "$SDKMGR" ] && { yes 2>/dev/null | "$SDKMGR" --licenses >/dev/null 2>&1; ok "Licencias del SDK aceptadas"; } \
  || echo "  · sdkmanager no encontrado: si Gradle pide licencias, acepta desde Android Studio (SDK Manager)."

# 4) Clave de DJI para los sabores con SDK
if [ "$SABOR" != "fly" ]; then
  KEYNAME="DJI_APP_KEY_V${SABOR#msdk}"
  grep -qs "^$KEYNAME=" "$HOME/.gradle/gradle.properties" ./gradle.properties 2>/dev/null \
    && ok "$KEYNAME presente" || fail "Falta $KEYNAME en ~/.gradle/gradle.properties (la app compilará pero DJI no activará el SDK)"
fi

# 5) adb y dispositivo
ADB="$(command -v adb || true)"; [ -z "$ADB" ] && [ -x "$SDK/platform-tools/adb" ] && ADB="$SDK/platform-tools/adb"
if [ -n "$ADB" ]; then
  ok "adb: $ADB"
  DEV=$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1}' | head -1)
  [ -n "$DEV" ] && ok "Dispositivo conectado: $DEV" || echo "  · Sin dispositivo USB (depuración USB activada): se generará solo el APK en salida/."
else echo "  · adb no encontrado: se generará solo el APK en salida/."; DEV=""; fi

[ "$CHECK" = 1 ] && { echo "== Comprobación terminada =="; exit 0; }

# 6) Compilar
echo "== Compilando (la primera vez descarga Gradle y dependencias; puede tardar varios minutos) =="
chmod +x ./gradlew
./gradlew --console=plain "assemble${TASK}Release" || die "La compilación falló" "Si el error es de un driver DJI (sabores msdk4/msdk5), prueba el sabor fly: ./instalar.sh fly"

APK=$(find app/build/outputs/apk/"$SABOR"/release -name '*.apk' 2>/dev/null | head -1)
[ -f "$APK" ] || die "No se encontró el APK generado"
mkdir -p salida && cp "$APK" "salida/SkyPlan-$SABOR.apk"
ok "APK listo: salida/SkyPlan-$SABOR.apk"

# 7) Instalar y abrir
if [ -n "$DEV" ]; then
  "$ADB" -s "$DEV" install -r "salida/SkyPlan-$SABOR.apk" && ok "Instalado en $DEV" || die "adb no pudo instalar" "Acepta el aviso de instalación en el dispositivo y repite"
  "$ADB" -s "$DEV" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 && ok "App abierta"
  echo "El icono ya está en el menú de apps. Para dejarlo en la pantalla de inicio: botón «Acceso directo» dentro de la app."
else
  echo "Copia salida/SkyPlan-$SABOR.apk al teléfono/control y ábrelo (permite «instalar apps desconocidas» para el explorador de archivos)."
fi
