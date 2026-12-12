# Cuadros Vivos (POC)

App Android (Kotlin + Compose) para poner imágenes en cuadros BLOOMIN8 a partir de una orden
hablada. Sin servidor: el móvil interpreta la orden, consigue la imagen, despierta el cuadro
por Bluetooth LE y la sube por la API HTTP local.

## Flujo

1. Orden por voz o texto: «pon un cuadro de ISS Vanguard en cada cuadro», «en el de la izquierda
   un póster de Star Wars», «genera una imagen de cumpleaños para Juan».
2. Gemini la convierte en: buscar o generar, consulta o prompt, y cuadros destino.
3. Buscar: Serper (Google Imágenes) o Brave, ordenando por cercanía a la proporción y resolución nativas
   (2160x3060, 12:17) y descargando una imagen distinta por cuadro.
   Generar: modelo de imagen de Gemini en vertical.
4. Vista previa con «Enviar», «Otras» o «Descartar».
5. Al enviar: ajuste a resolución nativa (cubrir y recortar), JPEG, despertar y subir.

## Compilar

Abrir la carpeta en Android Studio y ejecutar en el móvil, o `./gradlew assembleDebug`.
Versiones: AGP 8.7.3, Kotlin 2.0.21, Gradle 8.9, compileSdk/targetSdk 35, minSdk 26.

## Primer uso

1. Ajustes: clave de Gemini API y clave de Serper (o Brave). "Comprobar clave de Gemini" ajusta los modelos.
2. Cuadros: «Detectar cuadros» (con el móvil en la Wi-Fi de casa). Renombrarlos «Izquierda» y «Derecha».
3. «Probar» en cada cuadro para confirmar despertar, resolución y batería.
4. Pedir.

## Estructura

- `ai/` Gemini (interpretar, generar), Brave (buscar, puntuar, descargar), orquestación
- `frame/` API HTTP del cuadro, despertar BLE, detección en red, envío
- `engine/` ajuste de imagen a resolución nativa
- `data/` configuración y registro
- `ui/` pantalla única con cuatro pestañas

## Pruebas

Batería de pruebas automáticas en `app/src/androidTest` (paquete `pruebas`). No necesitan ni los
cuadros ni claves: usan cuadros BLOOMIN8 simulados (la misma API HTTP local) y servicios simulados
(Gemini, Serper, Brave y el generador gratuito), todo dentro del emulador.

- `LogicaTest`: encuadre, reparto entre dos cuadros, orden de resultados, intérprete local, configuración.
- `AlmacenTest`: configuración, registro, biblioteca, escenas, programación e historial.
- `ImagenTest`: composición a la resolución del cuadro, recorte, ajuste de color y orientación de las fotos.
- `CuadroTest`: API del cuadro, despertar (con sus reintentos), envío con reintento de subida y rotación.
- `FlujoTest`: de la petición a los cuadros (interpretar, buscar, revisar, generar, asignar, enviar, escenas, programación…).
- `InterfazTest`: la app manejada en pantalla (tocar, escribir, deslizar y arrastrar).

Cada compilación las ejecuta en el emulador (`scripts/tests.sh`) y publica el resumen en la rama
`screens`, en `tests/resumen.txt`, junto a las capturas. En local, con un emulador abierto:
`./gradlew connectedDebugAndroidTest`.

Los cuadros simulados también duermen: no contestan por la red hasta que les llega el pulso (un
Bluetooth simulado) y tardan en entrar en la Wi-Fi, y se les puede hacer fallar la conexión
Bluetooth, rechazar una subida, perder la respuesta o caerse a mitad.

Solo se puede comprobar con los cuadros delante: el Bluetooth de verdad, la detección en la red
de casa, que el repintado sea simultáneo, la rotación que hace el propio cuadro y las escenas
programadas en segundo plano.

## Cómo se envía a los cuadros

1. Se despierta cada cuadro con un pulso Bluetooth (0x01 y 0x00 en la característica f001) y se
   espera a que conteste por la Wi-Fi. Si el pulso falla o el cuadro no aparece, se repite durante
   minuto y medio como mucho.
2. Los cuadros que ya están listos esperan a los demás (45 s como mucho) y entonces la imagen sale
   hacia todos a la vez, para que repinten juntos. Se puede desactivar en ⚙ → Ajustes («Repintar
   los cuadros a la vez»): entonces cada cuadro recibe su imagen en cuanto despierta.
3. La imagen se sube siempre con `POST /upload?show_now=1` (subir y mostrar en una sola llamada),
   que es lo comprobado con los cuadros reales. Subir sin mostrar y ordenar `/show` después falló
   la primera vez que se usó con los cuadros de 28,5" (firmware 0.3.1), sin causa determinada, y
   ya no se usa para enviar.
4. Si una subida falla se le pregunta al cuadro: si ya muestra la imagen no se repite; si se ha
   dormido se le vuelve a despertar. El motivo y los tiempos quedan en ⚙ → Log.

## Pendiente de validar con los cuadros reales

- La rotación de fotos dentro del cuadro: sube sin mostrar (`show_now=0`) y después ordena
  `/show` con `play_type` 1, el mismo camino que falló al enviar.
- Nombres de modelo de Gemini (editables en Ajustes).

## Para publicar en Google Play

Las claves no pueden ir en la app: hará falta un backend propio que haga de intermediario.
Revisar también los términos de las APIs de búsqueda y el uso de imágenes con derechos de terceros.
