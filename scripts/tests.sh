#!/usr/bin/env bash
# Ejecuta la batería de pruebas en el emulador y deja el resultado en shots/tests,
# que se publica junto a las capturas en la rama "screens".
set +e
OUT=shots/tests
mkdir -p "$OUT"

if [ ! -f test-build.ok ]; then
  {
    echo "Las pruebas no compilaron; no se han ejecutado."
    grep -E "^e: |error:|FAILED|What went wrong" -A2 test-build.log 2>/dev/null | head -200
  } > "$OUT/resumen.txt"
  cat "$OUT/resumen.txt"
  exit 0
fi

# Instalación limpia: las pruebas parten de la app recién instalada, sin restos de las capturas.
adb uninstall app.cuadrosvivos >/dev/null 2>&1
adb uninstall app.cuadrosvivos.test >/dev/null 2>&1
adb logcat -c

timeout 30m ./gradlew --no-daemon connectedDebugAndroidTest -PbuildNumber="${GITHUB_RUN_NUMBER:-0}" > "$OUT/gradle.log" 2>&1
echo "gradle terminó con código $?" > "$OUT/estado.txt"

RES=app/build/outputs/androidTest-results/connected
python3 scripts/resumen_pruebas.py "$RES" "$OUT" | tee -a "$OUT/estado.txt"

# Lo que las propias pruebas dejan para revisar: capturas de las que fallan, imágenes preparadas
# para tinta por el motor real y sus tiempos.
EXTRA=app/build/outputs/connected_android_test_additional_output
if [ -d "$EXTRA" ]; then
  find "$EXTRA" -type f \( -name "*.png" -o -name "*.txt" \) -exec cp {} "$OUT/" \;
fi
# Del registro de Gradle basta el final; el completo ocupa demasiado.
tail -n 400 "$OUT/gradle.log" > "$OUT/gradle-final.log"
rm -f "$OUT/gradle.log"
adb logcat -d -t 1500 > "$OUT/logcat-final.txt" 2>/dev/null
head -n 60 "$OUT/resumen.txt"
exit 0
