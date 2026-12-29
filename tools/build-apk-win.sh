#!/usr/bin/env bash
# Compila Hwalux Launcher en Windows (Git Bash) sin Gradle: aapt2, kotlinc, R8 y apksigner.
# Uso: tools/build-apk-win.sh <carpeta de herramientas> [id-de-prueba carpeta-de-salida]
# Con id-de-prueba (p. ej. com.hwalux.test) genera una copia que se instala junto a la normal.
# Con HWALUX_TIENDA=1 sale la edición para las tiendas, con "-tienda" en el nombre: solo la firma definitiva,
# sin el servicio de accesibilidad, el reloj del bloqueo que depende de él ni el laboratorio (los Ajustes ocultan sus filas).
# La de tienda lleva su propio identificador, com.hwalux.home: con el mismo, una tienda actualizaría la completa a la recortada.
# La firma está fuera del proyecto, en ~/Hwalux-firma (o donde diga HWALUX_FIRMA). Quien no la tenga firma con una propia, que se crea
# sola la primera vez en .firma/: su APK no actualiza la publicada, hay que desinstalarla antes.
# Con HWALUX_GALERIA=1 sale la de AppGallery, con "-appgallery": completa (paneles, bloqueo, cápsula y profundidad), también con el
# identificador com.hwalux.home, pero sin Shizuku, sin el permiso que solo se da desde una computadora y sin el laboratorio.
# HWALUX_PUBLICA=1 firma solo con la definitiva, sin el historial de la de pruebas: es la que se publica.
# La carpeta debe contener bt/*/aapt2.exe (build-tools 36), pf/*/android.jar (platform 36) y kotlinc/.
# La profundidad del bloqueo usa LiteRT (app/libs) y un modelo de MediaPipe (app/src/depth, con su depth-NOTICE.txt):
# las clases van en las dos ediciones, pero el modelo y la librería nativa solo en la del teléfono.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd -W)"
TOOLS="$(cd "$1" && pwd -W)"
BT="$(dirname "$(ls "$TOOLS"/bt/*/aapt2.exe)")"
PLATFORM="$(ls "$TOOLS"/pf/*/android.jar)"
OLDKEY="$ROOT/tools/hwalux.keystore"
KEYS="${HWALUX_FIRMA:-$HOME/Hwalux-firma}"
if [ ! -f "$KEYS/hwalux-release.p12" ]; then
  KEYS="$ROOT/.firma"; mkdir -p "$KEYS"
  if [ ! -f "$KEYS/hwalux-release.p12" ]; then
    printf 'android' > "$KEYS/clave.txt"
    keytool -genkeypair -keystore "$KEYS/hwalux-release.p12" -storetype PKCS12 -storepass android -alias local -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Hwalux local build"
  fi
fi
KEYS="$(cd "$KEYS" && pwd -W)"
VERSION_CODE="$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' "$ROOT/app/build.gradle.kts")"
VERSION_NAME="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$ROOT/app/build.gradle.kts")"
SRC="$ROOT/app/src/main"
OUT="$(mktemp -d)"; OUT="$(cd "$OUT" && pwd -W)"
trap 'rm -rf "$OUT"' EXIT
TEST_ID="${2:-}"
STORE="${HWALUX_TIENDA:-}${HWALUX_GALERIA:-}"
RENAME="${TEST_ID:-${STORE:+com.hwalux.home}}"
APK="${3:-$ROOT/relases}/HwaluxLauncher-$VERSION_NAME${TEST_ID:+-test}${HWALUX_TIENDA:+-tienda}${HWALUX_GALERIA:+-appgallery}.apk"
mkdir -p "$ROOT/relases" "${3:-$ROOT/relases}" "$OUT/dex"
LIBS="$ROOT/app/libs/litert-1.4.2.jar;$ROOT/app/libs/litert-api-1.4.2.jar"
DEPTH="$ROOT/app/src/depth"
DEPTH_ASSETS=(); [ -n "${HWALUX_TIENDA:-}" ] || DEPTH_ASSETS=(-A "$DEPTH/assets")
# Iconos propios de quien compila (ver OwnIcons.kt): solo en su versión, nunca en la que se publica.
if [ -d "$ROOT/privado/assets" ] && [ -z "$STORE${HWALUX_PUBLICA:-}" ]; then DEPTH_ASSETS+=(-A "$ROOT/privado/assets"); echo "Con los iconos de privado/: este APK no se publica"; fi

sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.hwalux.launcher">|' \
  "$SRC/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
# La copia de pruebas lleva otro nombre, también en Accesibilidad. Su gesto de la barra no actúa: solo lo hace el launcher predeterminado.
if [ -n "$TEST_ID" ]; then sed -i -e 's/@string\/app_name/Hwalux (pruebas)/; s/"Hwalux Launcher"/"Hwalux (pruebas)"/' -e 's/"Hwalux: gestos"/"Hwalux (pruebas): gestos"/' -e "s/com\.hwalux\.launcher\.shizuku/$TEST_ID.shizuku/" "$OUT/AndroidManifest.xml"; fi
cp -r "$SRC/res" "$OUT/res"
if [ -n "${HWALUX_TIENDA:-}" ]; then
  sed -i -e '/<!-- Opcional, lo enciende cada persona en Accesibilidad/d' -e '/<service android:name=".RecentsGesture"/,/<\/service>/d' \
    -e '/<!-- Laboratorio: ya sin icono propio/d' -e '/<!-- Ocultar iconos del sistema/d' -e '/WRITE_SECURE_SETTINGS/d' -e '/<!-- Medir desde el ordenador/d' -e '/<profileable/d' "$OUT/AndroidManifest.xml"
  perl -0pi -e 's/\s*<activity\s+android:name="\.MainActivity".*?\/>//s' "$OUT/AndroidManifest.xml"
  perl -0pi -e 's/\s*<activity\s+android:name="\.Lock(Activity|Editor)".*?\/>//sg; s/\s*<!-- Prueba: reloj a pantalla completa.*?-->//s' "$OUT/AndroidManifest.xml"
  perl -0pi -e 's/\s*<!-- Shizuku.*?-->//sg; s/\s*<provider\s+android:name="\.ShizukuDoor".*?\/>//s; s/\s*<[^<>]*"moe\.shizuku[^<>]*\/>//sg' "$OUT/AndroidManifest.xml"
  rm "$OUT/res/xml/recents_gesture.xml"
  sed -i '/name="recents_gesture_/d' "$OUT"/res/values*/strings.xml
  ! grep -qi "accessib\|MainActivity\|RecentsGesture\|LockActivity\|LockEditor\|showWhenLocked\|shizuku" "$OUT/AndroidManifest.xml" || { echo "La edición de tienda aún declara algo que no debe" >&2; exit 1; }
fi
if [ -n "${HWALUX_GALERIA:-}" ]; then
  sed -i -e '/<!-- Laboratorio: ya sin icono propio/d' -e '/<!-- Ocultar iconos del sistema/d' -e '/WRITE_SECURE_SETTINGS/d' -e '/<!-- Medir desde el ordenador/d' -e '/<profileable/d' "$OUT/AndroidManifest.xml"
  perl -0pi -e 's/\s*<activity\s+android:name="\.MainActivity".*?\/>//s; s/\s*<!-- Shizuku.*?-->//sg; s/\s*<provider\s+android:name="\.ShizukuDoor".*?\/>//s; s/\s*<[^<>]*"moe\.shizuku[^<>]*\/>//sg' "$OUT/AndroidManifest.xml"
  ! grep -qi "MainActivity\|shizuku\|SECURE_SETTINGS\|profileable\|ACROSS_USERS" "$OUT/AndroidManifest.xml" || { echo "La edición de AppGallery aún declara algo que no debe" >&2; exit 1; }
  grep -q "RecentsGesture" "$OUT/AndroidManifest.xml" && grep -q "LockActivity" "$OUT/AndroidManifest.xml" || { echo "A la edición de AppGallery le falta el servicio o el bloqueo" >&2; exit 1; }
fi
"$BT/aapt2.exe" compile --dir "$OUT/res" -o "$OUT/res.zip"
"$BT/aapt2.exe" link -I "$PLATFORM" -A "$SRC/assets" ${DEPTH_ASSETS[@]+"${DEPTH_ASSETS[@]}"} --manifest "$OUT/AndroidManifest.xml" \
  --min-sdk-version 33 --target-sdk-version 36 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" -o "$OUT/base.apk" ${RENAME:+--rename-manifest-package "$RENAME"} "$OUT/res.zip"

java -Xmx2g -cp "$TOOLS/kotlinc/lib/kotlin-compiler.jar" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -kotlin-home "$TOOLS/kotlinc" -cp "$PLATFORM;$LIBS" -jvm-target 17 -no-reflect \
  -d "$OUT/classes.jar" "$SRC/java"

# R8 solo recorta el stdlib que no se usa; el código de la app se conserva entero y sin ofuscar.
# LiteRT, entero también: su parte nativa busca clases y campos por nombre.
printf '%s\n' '-dontobfuscate' '-dontoptimize' '-dontwarn **' '-keep class com.hwalux.launcher.** { *; }' '-keep class org.tensorflow.lite.** { *; }' '-keep class moe.shizuku.api.** { *; }' > "$OUT/r8.pro"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 33 --lib "$PLATFORM" \
  --pg-conf "$OUT/r8.pro" --output "$OUT/dex" "$OUT/classes.jar" "$TOOLS/kotlinc/lib/kotlin-stdlib.jar" \
  "$ROOT/app/libs/litert-1.4.2.jar" "$ROOT/app/libs/litert-api-1.4.2.jar"

cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && jar uMf "$OUT/unsigned.apk" classes.dex)
# El perfil que hace que Android deje la app compilada al instalarla (desde Android 15); sin él cada versión empieza interpretada.
mkdir -p "$OUT/perfil/assets/art-profile"
java -Dstdout.encoding=UTF-8 "$ROOT/tools/Perfil.java" "$OUT/dex/classes.dex" "$OUT/perfil/assets/art-profile/baseline.prof"
(cd "$OUT/perfil" && jar uMf "$OUT/unsigned.apk" assets)
if [ -z "${HWALUX_TIENDA:-}" ]; then
  mkdir -p "$OUT/native/lib/arm64-v8a" && cp "$DEPTH/jniLibs/arm64-v8a/"*.so "$OUT/native/lib/arm64-v8a/"
  (cd "$OUT/native" && jar uMf "$OUT/unsigned.apk" lib)
fi
"$BT/zipalign.exe" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
NEWKEY=(--ks "$KEYS/hwalux-release.p12" --ks-pass "file:$KEYS/clave.txt")
if [ -n "$STORE${HWALUX_PUBLICA:-}" ] || [ ! -f "$OLDKEY" ]; then
  java -jar "$BT/lib/apksigner.jar" sign "${NEWKEY[@]}" --v4-signing-enabled false --out "$APK" "$OUT/aligned.apk"
else
  # Con el historial de firmas se actualiza también lo instalado con la firma de pruebas.
  java -jar "$BT/lib/apksigner.jar" sign --ks "$OLDKEY" --ks-pass pass:android --next-signer "${NEWKEY[@]}" \
    --lineage "$KEYS/paso-de-firma.lineage" --rotation-min-sdk-version 33 --v4-signing-enabled false --out "$APK" "$OUT/aligned.apk"
fi
java -jar "$BT/lib/apksigner.jar" verify --verbose --print-certs "$APK" | head -8
ls -la "$APK"
