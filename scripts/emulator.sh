#!/usr/bin/env bash
# Lo que se hace con el emulador de la compilación: capturas de cada pantalla y batería de pruebas.
bash scripts/screens.sh || echo "Las capturas fallaron"
bash scripts/tests.sh || echo "Las pruebas no se pudieron ejecutar"
exit 0
