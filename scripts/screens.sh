#!/usr/bin/env bash
# Arranca la app en modo demostración (solo existe en emulador) y captura cada pantalla.
set -e
mkdir -p shots
adb install -r cuadros-vivos.apk >/dev/null

shot() {
  adb shell am force-stop app.cuadrosvivos
  adb shell am start -W -n app.cuadrosvivos/.ui.MainActivity --es demo "$2" >/dev/null
  sleep 7
  adb exec-out screencap -p > "shots/$1.png"
}

adb shell cmd uimode night yes
shot 01-pared wall
shot 02-ficha sheet
shot 03-encuadre adjust
shot 04-reparto split
shot 05-biblioteca library
shot 06-escenas scenes
shot 07-config settings
adb shell cmd uimode night no
shot 08-pared-claro wall
shot 09-ficha-claro sheet
ls -la shots
