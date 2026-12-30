# Wallmuse (POC, antes «Cuadros Vivos»)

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
- `engine/` ajuste de imagen a resolución nativa y preparación para tinta (`Ink.kt`)
- `data/` configuración, distribución de la casa (`Layout.kt`), biblioteca, escenas y registro
- `ui/` pantalla única con cuatro pestañas; `DecoratorScreens.kt`: preparar para tinta y pestaña Casa

## Decorador (fase 1)

Lo que hay hecho del «Skill Decorador»: la casa, identificar, preparar para tinta y enviar lo
preparado sin retoques. La foto de la estancia, la búsqueda en museos y la calibración son fases
posteriores.

**La casa** (⚙ → Casa). Cada cuadro cuelga en una pared de una habitación, de izquierda a derecha,
y los que se ven juntos se unen en un grupo (díptico, tríptico o conjunto libre). «Identificar
cuadros» envía a cada uno un número grande con su nombre; «Volver a poner lo que había» repone la
última imagen enviada desde la app. Con la casa dada de alta, la pared agrupa los cuadros por
habitación, la voz entiende «los del salón» o «el de la izquierda del salón», y una escena cuyos
cuadros son de una misma habitación o grupo se aplica por puestos: su imagen de la izquierda va
al cuadro que cuelgue a la izquierda.

**Preparar para tinta** (ficha de una imagen → «Preparar para tinta…», o ficha de un cuadro →
«Tinta…»). Todo en el móvil y en Kotlin puro (`engine/Ink.kt`):

1. Recorte de la obra: se aparta el fondo de la foto (lo unido al borde por cambios suaves) y,
   dentro, se busca el papel por el salto de luminosidad con el montaje. Si no hay salto claro
   (una seda tan clara como el papel) se recorta a mano.
2. Papel a blanco: el fondo se estima con un cierre morfológico a dos escalas más un desenfoque,
   y la imagen se divide por él. La escala pequeña quita manchas suaves; la grande respeta las aguadas.
3. Tinta: gris neutro con niveles (blanco forzado por encima de 238) y gamma de 1,15 a 1,6 según
   lo densa que sea la obra, o la que se elija.
4. Sellos: las manchas de rojo saturado, compactas y pequeñas, se repintan en rojo puro.
5. Colocación: tamaño, margen y lado al que se apoya. En un díptico o tríptico cada obra se pega
   al borde que da al centro del grupo. Una obra mucho más estrecha que el panel se propone
   ampliada sobre su parte con más peso.
6. Tramado Floyd–Steinberg a negro y blanco, con los sellos en rojo: modo Tinta. En Monocromo no
   hay rojo. El modo Color (las seis tintas del panel) no está hecho.

El resultado es un PNG a la resolución exacta del cuadro, que queda en la biblioteca con una vista
reducida y una nota de sus ajustes (`.img`, `.img.pv`, `.img.ink`).

**Envío sin retoques.** Lo preparado nunca se reescala ni recibe el ajuste de imagen. Cómo llega
al panel depende del cuadro:

- **Como JPEG** (`/upload`, lo único que admite la subida normal): calidad 100 y tamaño exacto.
  No es idéntico al PNG. El codificador de Android guarda el color a media resolución (4:2:0), así
  que el borde de lo rojo pierde nitidez; el negro y el blanco no cambian. Además el cuadro vuelve
  a tramar lo que recibe.
- **Envío exacto, punto por punto** (`/image/dataUpload`, solo el panel de 28,5″ en vertical): la
  imagen viaja ya como tintas, cuatro bits por punto, y el cuadro la pinta sin descomprimir ni
  tramar. La API del fabricante solo dice que esa ruta admite «datos ya tramados»; el formato (dos
  puntos por byte, el izquierdo en los bits altos; negro 1, blanco 2, amarillo 3, rojo 4, azul 6,
  verde 7; 3.304.800 bytes) es el del proyecto público
  [bloomin8-esp32-photoframe-server-bridge](https://github.com/EarlOu/bloomin8-esp32-photoframe-server-bridge).
  Por eso va desactivado hasta comprobarlo en cada cuadro: ⚙ → Casa → «Probar envío exacto» manda
  una tarjeta con las seis tintas y pregunta cómo se ve. Si el cuadro rechaza la ruta, la imagen va
  como JPEG y el envío exacto se desactiva solo en ese cuadro. El cuadro no guarda estos datos
  entre sus imágenes: cada envío sustituye al anterior (`cuadrosvivos.bin`).

Vale igual para un PNG de colores puros preparado fuera de la app y compartido con ella: se
reconoce por sus colores. Entre las anteriores de cada cuadro queda el PNG original, sin pérdida.
Si la imagen preparada se pone en un cuadro de otro tamaño, o se amplía a mano, se recompone como
cualquier otra y se avisa.

### Modos especiales para el panel

«Preparar para el panel…» deja una imagen lista para el cuadro, a su resolución exacta:

- **Color fiel** (fotos, pósters, cuadros en color): la app reparte cada punto entre las seis
  tintas (tramado Floyd–Steinberg contra el aspecto aproximado de cada tinta), con un 10 % más de
  contraste y saturación si se deja activado. Con el envío exacto llega punto por punto; a un
  cuadro sin él se envía la versión sin tramar (`.ct`) y el cuadro trama.
- **Tinta china** (pintura a tinta, caligrafía, sellos): papel a blanco, tinta en negro, sellos en rojo.
- **Blanco y negro** (fotos en B/N, dibujos, grabados).

En la biblioteca y en los resultados cada imagen lleva su resolución con un punto de color
(verde: llena el cuadro más grande sin ampliar; ámbar: hasta ×1,5; rojo: más) y, si está
preparada, su modo. Se puede filtrar por ambas cosas.

## Backlog

Ideas apuntadas, sin empezar:

- **Copia de seguridad.** Biblioteca, escenas y preparadas a un álbum propio de Google Fotos
  (p. ej. «Wallmuse») o a una carpeta de Drive. El álbum de Google Fotos serviría además para
  elegir desde ahí qué poner, y otro álbum podría ser la rotación (una foto cada hora).
- **Decorador, fase 2.** Foto de la habitación → análisis con Gemini (colores, estilo, luz) →
  propuestas de obras de museos de dominio público (Met, Art Institute of Chicago, Cleveland) por
  parejas → vista previa sobre la foto → preparar y enviar. Fase 3: calibración y luz.
- **Otros modelos de cuadro.** Separar lo que hoy es BLOOMIN8 (despertar por Bluetooth, API local,
  envío exacto) detrás de una interfaz de «controlador» por marca, con un cuadro simulado por
  modelo para probar sin tenerlo. Candidatos según documentación pública de cada fabricante.
- **iOS.** Pasar la lógica (motor de tinta, búsqueda, escenas, controladores) a Kotlin
  Multiplatform y hacer la interfaz en Compose Multiplatform o SwiftUI. Hace falta un Mac o
  compilación en la nube (GitHub Actions con macOS) y cuenta de desarrollador de Apple.
- **Publicación en Google Play.** Nombre elegido: **Wallmuse** (comprobar antes en la EUIPO y en
  Google Play; ficha sugerida «Wallmuse – e-ink smart frames»). Identificador definitivo del
  paquete (hoy `app.cuadrosvivos`; al cambiarlo, Play lo trata como app nueva), clave de firma privada, quitar el
  actualizador propio (`REQUEST_INSTALL_PACKAGES`) y el modo demostración, política de privacidad
  (claves de API en el móvil, nada en servidores) y ficha con capturas.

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
- `DecoradorTest`: la casa y sus grupos, la voz y las escenas por puestos, la preparación para
  tinta sobre una pintura de ejemplo (recorte, papel, sellos, colocación), el envío sin retoques,
  el envío exacto punto por punto (empaquetado, vuelta a JPEG si el cuadro no lo admite, tarjeta de
  prueba) e identificar.

Las pruebas de tinta dejan en la rama `screens` lo que produce el motor de verdad, para poder
verlo (`tests/tinta-*.png`, `tests/tarjeta-prueba.png`), y lo que hace el codificador JPEG del
sistema con el rojo (`tests/jpeg-del-sistema.txt`).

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

- La preparación para tinta solo se ha probado con una pintura sintética. Falta verla con
  originales de museo y en el panel: que el recorte automático acierte y que el papel quede limpio.
- El envío exacto no se ha probado con ningún cuadro: el formato sale de un proyecto de terceros.
  Falta ver la tarjeta de prueba en los de 28,5″ (firmware 0.3.1): que los colores coincidan con
  su nombre, que no salga girada y qué contesta el cuadro. Para el de 13,3″ no hay formato conocido.
- Como JPEG, falta ver en el panel cuánto se nota el borde del rojo y si aparecen puntos de color.
- La rotación de fotos dentro del cuadro: sube sin mostrar (`show_now=0`) y después ordena
  `/show` con `play_type` 1, el mismo camino que falló al enviar.
- Nombres de modelo de Gemini (editables en Ajustes).

## Para publicar en Google Play

Las claves no pueden ir en la app: hará falta un backend propio que haga de intermediario.
Revisar también los términos de las APIs de búsqueda y el uso de imágenes con derechos de terceros.
