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
# La búsqueda en la biblioteca con el teclado abierto: los resultados deben seguir a la vista.
adb shell input tap 400 1380
sleep 2
adb shell input text panor
sleep 3
adb exec-out screencap -p > shots/10-busqueda.png
shot 06-escenas scenes
shot 07-config settings
adb shell cmd uimode night no
shot 08-pared-claro wall
shot 09-ficha-claro sheet
# La casa dada de alta: pared agrupada por habitaciones, la pestaña Casa y la preparación para tinta.
adb shell cmd uimode night yes
shot 11-pared-casa home
shot 12-casa rooms
shot 13-tinta prep
adb shell cmd uimode night no
ls -la shots
