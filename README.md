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

## Pendiente de validar con los cuadros reales

- Despertar BLE (característica f001) y nombre con el que se anuncian por Bluetooth.
- Que `/upload` acepte un JPEG de 2160x3060 tal cual.
- Nombres de modelo de Gemini (editables en Ajustes).

## Para publicar en Google Play

Las claves no pueden ir en la app: hará falta un backend propio que haga de intermediario.
Revisar también los términos de las APIs de búsqueda y el uso de imágenes con derechos de terceros.
