package app.cuadrosvivos.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import app.cuadrosvivos.data.FrameGroup
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Rectángulo dentro de una imagen, en fracciones (0 a 1) de su ancho y de su alto. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /** Abarca prácticamente toda la imagen. */
    fun isFull(): Boolean = left <= 0.02f && top <= 0.02f && right >= 0.98f && bottom >= 0.98f

    /** El mismo rectángulo, ordenado, dentro de la imagen y con un tamaño mínimo. */
    fun sane(): Area {
        val l = min(left, right).coerceIn(0f, 0.95f)
        val t = min(top, bottom).coerceIn(0f, 0.95f)
        val r = max(left, right).coerceIn(l + 0.05f, 1f)
        val b = max(top, bottom).coerceIn(t + 0.05f, 1f)
        return Area(l, t, r, b)
    }

    companion object {
        val FULL = Area(0f, 0f, 1f, 1f)
    }
}

/**
 * Cómo se prepara una obra para un panel de tinta electrónica. Los valores de partida son los
 * que dieron buen resultado en la prueba real con los cuadros del salón.
 */
data class InkSpec(
    /** Paleta final: "color" (las seis tintas), "tinta" (negro, blanco y rojo) o "mono" (negro y blanco). */
    val mode: String = FrameGroup.MODE_INK,
    /** Quitar el montaje, la seda y el fondo del museo, dejando solo la obra. */
    val autoCrop: Boolean = true,
    /** Recorte puesto a mano; si no hay, el detectado. */
    val crop: Area? = null,
    /** Llevar el papel a blanco: fuera el amarilleo y las manchas de humedad. */
    val paperWhite: Boolean = true,
    /** Repintar los sellos en rojo puro (solo en modo tinta). */
    val seals: Boolean = true,
    /** Gamma de la tinta, de 1,15 (trazo grueso) a 1,6 (trazo fino); 0 = la elige la app. */
    val gamma: Float = 0f,
    /** Todo gris más claro que este valor pasa a blanco puro, para que el fondo no saque puntos sueltos. */
    val white: Int = 238,
    /** Tamaño: 1 = la obra entera, lo más grande que cabe; más de 1 la amplía y recorta lo que sobra. */
    val size: Float = 1f,
    /** Hacia dónde se apoya en horizontal: 0 = pegada a la izquierda, 1 = a la derecha. */
    val ax: Float = 0.5f,
    /** Y en vertical: 0 = arriba, 1 = abajo. */
    val ay: Float = 0.5f,
    /** Margen blanco arriba y abajo, como fracción del alto (0 a 0,03); nada si la obra sangra. */
    val margin: Float = 0.015f,
    /** Solo en color: un 10 % más de contraste y de saturación, que el panel apaga los colores. */
    val vivid: Boolean = true,
) {
    val isColor: Boolean get() = mode == FrameGroup.MODE_COLOR

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("mode", mode)
        o.put("autoCrop", autoCrop)
        val c = crop
        if (c != null) o.put("crop", "${c.left},${c.top},${c.right},${c.bottom}")
        o.put("paperWhite", paperWhite)
        o.put("seals", seals)
        o.put("gamma", gamma.toDouble())
        o.put("white", white)
        o.put("size", size.toDouble())
        o.put("ax", ax.toDouble())
        o.put("ay", ay.toDouble())
        o.put("margin", margin.toDouble())
        o.put("vivid", vivid)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): InkSpec {
            val parts = o.optString("crop").split(",").mapNotNull { it.trim().toFloatOrNull() }
            return InkSpec(
                mode = o.optString("mode").let { if (FrameGroup.MODES.contains(it)) it else FrameGroup.MODE_INK },
                autoCrop = o.optBoolean("autoCrop", true),
                crop = if (parts.size == 4) Area(parts[0], parts[1], parts[2], parts[3]).sane() else null,
                paperWhite = o.optBoolean("paperWhite", true),
                seals = o.optBoolean("seals", true),
                gamma = o.optDouble("gamma", 0.0).toFloat(),
                white = o.optInt("white", 238).coerceIn(150, 254),
                size = o.optDouble("size", 1.0).toFloat(),
                ax = o.optDouble("ax", 0.5).toFloat(),
                ay = o.optDouble("ay", 0.5).toFloat(),
                margin = o.optDouble("margin", 0.015).toFloat(),
                vivid = o.optBoolean("vivid", true),
            )
        }
    }
}

/**
 * Lo que se sabe de una obra al examinarla: su tamaño, dónde está la obra dentro de la foto,
 * cuánta tinta lleva, la gamma que le va y a qué altura está su parte con más peso.
 */
class InkScan(
    val width: Int,
    val height: Int,
    val box: Area,
    val density: Float,
    val gamma: Float,
    val weightY: Float,
)

/** Imagen preparada. upscale: cuánto hubo que ampliar el original; seals: sellos repintados en rojo. */
class InkResult(val bitmap: Bitmap, val gamma: Float, val upscale: Float, val seals: Int, val blank: Float)

/**
 * Preparación de obras para tinta electrónica, toda en el móvil: recorte de la obra, papel a
 * blanco, tinta en gris neutro, sellos en rojo puro, colocación en el panel y tramado a la
 * paleta real. Lo que sale tiene solo los colores del panel, a su resolución exacta.
 */
object Ink {
    const val MAX_UPSCALE = 1.5f

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val RED = 0xFFFF0000.toInt()

    // Marcas por píxel.
    private const val SOFT = 1 // rojizo
    private const val STRICT = 2 // rojo saturado
    private const val SEEN = 4 // ya contado en una mancha
    private const val SEAL = 8 // parte de un sello

    /** Colores que puede dar un panel Spectra 6. */
    private val PANEL = intArrayOf(
        BLACK, WHITE, RED,
        0xFFFFFF00.toInt(), 0xFF0000FF.toInt(), 0xFF00FF00.toInt(),
    )

    private fun percentile(hist: IntArray, total: Int, fraction: Float): Int {
        val goal = (total * fraction).toInt()
        var seen = 0
        for (v in hist.indices) {
            seen += hist[v]
            if (seen > goal) return v
        }
        return hist.size - 1
    }

    /**
     * Del primer al último tramo de valores que llegan al umbral. Los tramos muy cortos (una línea
     * suelta, el borde difuminado de un objeto) no cuentan, salvo que no haya otros. Se toma de
     * extremo a extremo, y no el tramo más largo, para que un trazo oscuro que cruce el papel de
     * arriba abajo no lo parta en dos. Devuelve null si ningún valor llega.
     */
    private fun extent(values: FloatArray, threshold: Float): IntArray? {
        val n = values.size
        val least = max(2, (n * 0.015f).roundToInt())
        var first = -1
        var last = -1
        var longestStart = -1
        var longestEnd = -1
        var start = -1
        for (i in 0..n) {
            val on = i < n && values[i] >= threshold
            if (on && start < 0) start = i
            if (!on && start >= 0) {
                val end = i - 1
                if (longestStart < 0 || end - start > longestEnd - longestStart) {
                    longestStart = start
                    longestEnd = end
                }
                if (end - start + 1 >= least) {
                    if (first < 0) first = start
                    last = end
                }
                start = -1
            }
        }
        if (first >= 0) return intArrayOf(first, last)
        if (longestStart >= 0) return intArrayOf(longestStart, longestEnd)
        return null
    }

    /** Fondo de la foto: todo lo que está unido al borde por cambios suaves de luminosidad. */
    private fun floodBorder(lum: IntArray, w: Int, h: Int): BooleanArray {
        val seen = BooleanArray(w * h)
        var stack = IntArray(4096)
        var sp = 0
        for (i in 0 until w * h) {
            val x = i % w
            val y = i / w
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1) {
                seen[i] = true
                if (sp == stack.size) stack = stack.copyOf(sp * 2)
                stack[sp++] = i
            }
        }
        val lastRow = w * (h - 1)
        while (sp > 0) {
            val p = stack[--sp]
            val v = lum[p]
            val x = p % w
            for (d in 0 until 4) {
                val n = when (d) {
                    0 -> if (x > 0) p - 1 else -1
                    1 -> if (x < w - 1) p + 1 else -1
                    2 -> if (p >= w) p - w else -1
                    else -> if (p < lastRow) p + w else -1
                }
                if (n < 0 || seen[n] || abs(lum[n] - v) > 5) continue
                seen[n] = true
                if (sp == stack.size) stack = stack.copyOf(sp * 2)
                stack[sp++] = n
            }
        }
        return seen
    }

    /**
     * Rectángulo (x0, x1, y0, y1, ambos extremos dentro) que ocupa una máscara, buscado dentro de
     * otro: de la primera a la última fila y columna donde hay bastantes puntos marcados. La
     * primera pasada es generosa (un rollo estrecho en una foto ancha ocupa poco de cada fila);
     * las siguientes ya exigen un 30 %. Devuelve null si la máscara está vacía.
     */
    private fun bounds(mask: BooleanArray, w: Int, within: IntArray): IntArray? {
        var x0 = within[0]
        var x1 = within[1]
        var y0 = within[2]
        var y1 = within[3]
        for (pass in 0 until 3) {
            val threshold = if (pass == 0) 0.08f else 0.3f
            val rows = FloatArray(y1 - y0 + 1)
            for (y in y0..y1) {
                var n = 0
                for (x in x0..x1) if (mask[y * w + x]) n++
                rows[y - y0] = n / (x1 - x0 + 1).toFloat()
            }
            val ys = extent(rows, threshold) ?: return null
            val ny0 = y0 + ys[0]
            val ny1 = y0 + ys[1]
            val cols = FloatArray(x1 - x0 + 1)
            for (x in x0..x1) {
                var n = 0
                for (y in ny0..ny1) if (mask[y * w + x]) n++
                cols[x - x0] = n / (ny1 - ny0 + 1).toFloat()
            }
            val xs = extent(cols, threshold) ?: return null
            val nx0 = x0 + xs[0]
            val nx1 = x0 + xs[1]
            x0 = nx0
            x1 = nx1
            y0 = ny0
            y1 = ny1
        }
        return intArrayOf(x0, x1, y0, y1)
    }

    /**
     * Dónde está la obra dentro de la foto del museo. Primero se aparta el fondo (lo que rodea a
     * la obra, sea negro, gris o blanco) y después, dentro de lo que queda, se busca el papel: la
     * zona clara, separada del montaje por el salto de luminosidad. Si no hay un salto claro, se
     * devuelve toda la imagen y el recorte se ajusta a mano.
     */
    private fun detect(px: IntArray, w: Int, h: Int): Area {
        val n = w * h
        val lum = IntArray(n)
        for (i in 0 until n) {
            val c = px[i]
            lum[i] = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
        }
        var x0 = 0
        var x1 = w - 1
        var y0 = 0
        var y1 = h - 1

        // 1) El objeto fotografiado: lo que no es fondo. Solo cuenta si es un rectángulo macizo
        //    rodeado de fondo liso; unas ramas sobre un papel que llena la foto no lo son.
        val background = floodBorder(lum, w, h)
        val solid = BooleanArray(n)
        var solidCount = 0
        for (i in 0 until n) {
            if (!background[i]) {
                solid[i] = true
                solidCount++
            }
        }
        val share = solidCount / n.toFloat()
        val o = if (share >= 0.04f && share <= 0.97f) bounds(solid, w, intArrayOf(0, w - 1, 0, h - 1)) else null
        if (o != null) {
            val ow = o[1] - o[0] + 1
            val oh = o[3] - o[2] + 1
            var inside = 0
            for (y in o[2]..o[3]) {
                for (x in o[0]..o[1]) if (solid[y * w + x]) inside++
            }
            val area = ow * oh
            val outside = (solidCount - inside) / max(1, n - area).toFloat()
            if (inside >= 0.85f * area && outside <= 0.03f && ow >= w * 0.2f && oh >= h * 0.2f) {
                // Dos puntos hacia dentro: el borde del objeto sale difuminado con el fondo.
                x0 = o[0] + 2
                x1 = o[1] - 2
                y0 = o[2] + 2
                y1 = o[3] - 2
            }
        }

        // 2) Dentro, el papel.
        val hist = IntArray(256)
        var total = 0
        for (y in y0..y1) {
            for (x in x0..x1) {
                hist[lum[y * w + x]]++
                total++
            }
        }
        val paper = percentile(hist, total, 0.85f)
        if (paper >= 60) {
            val threshold = (paper * 0.72f).toInt()
            val bright = BooleanArray(n)
            for (i in 0 until n) bright[i] = lum[i] >= threshold
            val p = bounds(bright, w, intArrayOf(x0, x1, y0, y1))
            if (p != null && p[1] - p[0] + 1 >= (x1 - x0 + 1) * 0.25f && p[3] - p[2] + 1 >= (y1 - y0 + 1) * 0.25f) {
                x0 = p[0]
                x1 = p[1]
                y0 = p[2]
                y1 = p[3]
            }
        }
        if (x0 == 0 && y0 == 0 && x1 == w - 1 && y1 == h - 1) return Area.FULL
        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        // Un pequeño margen hacia dentro, para no arrastrar la sombra del borde del papel.
        val inX = max(1, (bw * 0.006f).roundToInt())
        val inY = max(1, (bh * 0.006f).roundToInt())
        val box = Area(
            (x0 + inX) / w.toFloat(),
            (y0 + inY) / h.toFloat(),
            (x1 + 1 - inX) / w.toFloat(),
            (y1 + 1 - inY) / h.toFloat(),
        )
        return if (box.isFull()) Area.FULL else box
    }

    /**
     * Máximo (dilatación) o mínimo (erosión) de la vecindad de cada punto. Dilatar y luego
     * erosionar es el cierre: tapa lo oscuro más fino que la vecindad y deja lo demás como estaba.
     */
    private fun extreme(src: FloatArray, w: Int, h: Int, radius: Int, highest: Boolean): FloatArray {
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val from = max(0, x - radius)
                val to = min(w - 1, x + radius)
                var best = src[row + from]
                for (k in from + 1..to) {
                    val v = src[row + k]
                    if (if (highest) v > best else v < best) best = v
                }
                tmp[row + x] = best
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            for (y in 0 until h) {
                val from = max(0, y - radius)
                val to = min(h - 1, y + radius)
                var best = tmp[from * w + x]
                for (k in from + 1..to) {
                    val v = tmp[k * w + x]
                    if (if (highest) v > best else v < best) best = v
                }
                out[y * w + x] = best
            }
        }
        return out
    }

    private fun closing(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray =
        extreme(extreme(src, w, h, radius, true), w, h, radius, false)

    private fun kernel(sigma: Float): FloatArray {
        val radius = max(1, ceil(sigma * 2.5f).toInt())
        val k = FloatArray(radius * 2 + 1)
        var sum = 0f
        for (i in k.indices) {
            val d = (i - radius).toFloat()
            k[i] = exp(-(d * d) / (2f * sigma * sigma))
            sum += k[i]
        }
        for (i in k.indices) k[i] /= sum
        return k
    }

    /** Desenfoque gaussiano, repitiendo los bordes. */
    private fun blur(src: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
        val k = kernel(sigma)
        val radius = k.size / 2
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var acc = 0f
                for (i in k.indices) {
                    val xx = (x + i - radius).coerceIn(0, w - 1)
                    acc += src[row + xx] * k[i]
                }
                tmp[row + x] = acc
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var acc = 0f
                for (i in k.indices) {
                    val yy = (y + i - radius).coerceIn(0, h - 1)
                    acc += tmp[yy * w + x] * k[i]
                }
                out[y * w + x] = acc
            }
        }
        return out
    }

    /**
     * Fondo del papel en cada canal (rojo, verde, azul), a partir de las medias por celda. Se
     * hace un cierre a dos escalas: el pequeño sigue las manchas suaves del papel y el grande
     * salta por encima de las aguadas. Donde los dos se parecen (una mancha de humedad, el papel
     * más tostado en una zona) manda el pequeño y la mancha desaparece; donde se separan (tinta)
     * manda el grande y la aguada conserva su tono.
     */
    private fun paperMaps(means: Array<FloatArray>, w: Int, h: Int): Array<FloatArray> {
        val side = max(w, h)
        val rs = max(2, (side * 0.03f).roundToInt())
        val rl = max(rs + 2, (side * 0.12f).roundToInt())
        val small = Array(3) { closing(means[it], w, h, rs) }
        val large = Array(3) { closing(means[it], w, h, rl) }
        val n = w * h
        val hist = IntArray(256)
        val lumLarge = FloatArray(n)
        for (i in 0 until n) {
            val l = large[0][i] * 0.30f + large[1][i] * 0.59f + large[2][i] * 0.11f
            lumLarge[i] = l
            hist[l.toInt().coerceIn(0, 255)]++
        }
        val level = percentile(hist, n, 0.9f).toFloat()
        val weight = FloatArray(n)
        for (i in 0 until n) {
            // Una masa oscura mayor que la escala grande no es papel: no se la sigue hasta abajo.
            val lift = max(1f, 0.72f * level / max(lumLarge[i], 1f))
            if (lift > 1f) {
                large[0][i] *= lift
                large[1][i] *= lift
                large[2][i] *= lift
            }
            val l = lumLarge[i] * lift
            val sm = small[0][i] * 0.30f + small[1][i] * 0.59f + small[2][i] * 0.11f
            val r = ((sm / max(l, 1f) - 0.86f) / 0.07f).coerceIn(0f, 1f)
            weight[i] = r * r * (3f - 2f * r)
        }
        val sigma = max(1.5f, rs * 0.5f)
        return Array(3) { c ->
            val mixed = FloatArray(n)
            for (i in 0 until n) {
                val l = large[c][i]
                mixed[i] = l + (min(small[c][i], l) - l) * weight[i]
            }
            val out = blur(mixed, w, h, sigma)
            for (i in 0 until n) if (out[i] < 8f) out[i] = 8f
            out
        }
    }

    /**
     * Recorre la zona de la obra (x0..x1, y0..y1, sin incluir los finales) y deja, por píxel, su
     * luminosidad con el papel ya llevado a blanco y las marcas de rojo. El fondo del papel se
     * estima a baja resolución y la imagen se divide por él: así se van el tono amarillo y las
     * manchas de humedad, que son cambios suaves, y se quedan los trazos.
     */
    private fun clean(
        px: IntArray,
        w: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        paperWhite: Boolean,
        lum: ByteArray,
        flags: ByteArray,
    ) {
        val vw = x1 - x0
        val vh = y1 - y0
        if (vw <= 0 || vh <= 0) return
        // El fondo del papel cambia despacio: basta un mapa de unas 160 celdas de lado.
        val q = max(1, max(vw, vh) / 160)
        val sw = (vw + q - 1) / q
        val sh = (vh + q - 1) / q
        var mapR = FloatArray(0)
        var mapG = FloatArray(0)
        var mapB = FloatArray(0)
        if (paperWhite) {
            val sumR = FloatArray(sw * sh)
            val sumG = FloatArray(sw * sh)
            val sumB = FloatArray(sw * sh)
            val count = IntArray(sw * sh)
            for (y in y0 until y1) {
                val j = (y - y0) / q
                var idx = y * w + x0
                for (k in 0 until vw) {
                    val c = px[idx]
                    val cell = j * sw + k / q
                    sumR[cell] += ((c shr 16) and 255).toFloat()
                    sumG[cell] += ((c shr 8) and 255).toFloat()
                    sumB[cell] += (c and 255).toFloat()
                    count[cell]++
                    idx++
                }
            }
            for (i in count.indices) {
                val n = max(1, count[i]).toFloat()
                sumR[i] /= n
                sumG[i] /= n
                sumB[i] /= n
            }
            val maps = paperMaps(arrayOf(sumR, sumG, sumB), sw, sh)
            mapR = maps[0]
            mapG = maps[1]
            mapB = maps[2]
        }
        // Para cada columna, entre qué dos celdas del mapa cae y con qué peso.
        val cellOf = IntArray(vw)
        val weightOf = FloatArray(vw)
        for (k in 0 until vw) {
            val f = ((k + 0.5f) / q - 0.5f).coerceIn(0f, (sw - 1).toFloat())
            val i = min(f.toInt(), max(0, sw - 2))
            cellOf[k] = i
            weightOf[k] = f - i
        }
        val rowR = FloatArray(sw)
        val rowG = FloatArray(sw)
        val rowB = FloatArray(sw)
        for (y in y0 until y1) {
            if (paperWhite) {
                val f = ((y - y0 + 0.5f) / q - 0.5f).coerceIn(0f, (sh - 1).toFloat())
                val j = min(f.toInt(), max(0, sh - 2))
                val j1 = min(sh - 1, j + 1)
                val wy = f - j
                for (i in 0 until sw) {
                    rowR[i] = mapR[j * sw + i] + (mapR[j1 * sw + i] - mapR[j * sw + i]) * wy
                    rowG[i] = mapG[j * sw + i] + (mapG[j1 * sw + i] - mapG[j * sw + i]) * wy
                    rowB[i] = mapB[j * sw + i] + (mapB[j1 * sw + i] - mapB[j * sw + i]) * wy
                }
            }
            var idx = y * w + x0
            for (k in 0 until vw) {
                val c = px[idx]
                var r = (c shr 16) and 255
                var g = (c shr 8) and 255
                var b = c and 255
                if (paperWhite) {
                    val i = cellOf[k]
                    val i1 = min(sw - 1, i + 1)
                    val wx = weightOf[k]
                    r = min(255, (r * 255f / (rowR[i] + (rowR[i1] - rowR[i]) * wx)).toInt())
                    g = min(255, (g * 255f / (rowG[i] + (rowG[i1] - rowG[i]) * wx)).toInt())
                    b = min(255, (b * 255f / (rowB[i] + (rowB[i1] - rowB[i]) * wx)).toInt())
                }
                lum[idx] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
                val red = r - max(g, b)
                var mark = 0
                if (red >= 30 && r >= 90) mark = SOFT
                if (red >= 70 && r >= 110 && abs(g - b) <= 80) mark = mark or STRICT
                flags[idx] = mark.toByte()
                idx++
            }
        }
    }

    /**
     * Punto negro: lo más oscuro de la obra (su 0,5 %) y un poco más, para que la tinta cargada
     * salga negra del todo y no con puntos blancos sueltos. Con tope, para no oscurecer de más
     * una obra pálida.
     */
    private fun blackPoint(lum: ByteArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val hist = IntArray(256)
        var total = 0
        for (y in y0 until y1) {
            var idx = y * w + x0
            for (k in x0 until x1) {
                hist[lum[idx].toInt() and 255]++
                total++
                idx++
            }
        }
        if (total == 0) return 0
        return min(percentile(hist, total, 0.005f) + 12, 90)
    }

    /** Niveles (del punto negro al blanco forzado) y, encima, la curva gamma de la tinta. */
    private fun curve(black: Int, white: Int, gamma: Float): IntArray {
        val top = max(black + 16, white)
        val table = IntArray(256)
        for (v in 0..255) {
            val t = ((v - black) / (top - black).toFloat()).coerceIn(0f, 1f)
            table[v] = (255f * t.toDouble().pow(gamma.toDouble()).toFloat()).roundToInt().coerceIn(0, 255)
        }
        return table
    }

    /**
     * Sellos: manchas de rojo saturado, compactas y pequeñas. Las que lo son se marcan enteras
     * (con un pequeño margen alrededor, para coger sus bordes) y saldrán en rojo puro. Una mancha
     * rosada suelta no llega a rojo saturado y se queda en gris. Devuelve cuántos sellos hay.
     */
    private fun markSeals(flags: ByteArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val scale = w / 2160f
        val minArea = max(9, (scale * scale * 200f).toInt())
        val maxSide = max(8, (w * 0.2f).toInt())
        val minSide = max(3, (w * 0.006f).toInt())
        val pad = max(1, w / 540)
        var stack = IntArray(4096)
        var found = 0
        // Cajas de los sellos ya aceptados (x0, y0, x1, y1 de cada uno), para no contar dos veces
        // los caracteres sueltos que van dentro de un sello de trazo.
        var boxes = IntArray(64)
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val start = y * w + x
                val first = flags[start].toInt()
                if (first and STRICT == 0 || first and SEEN != 0) continue
                var sp = 0
                stack[sp++] = start
                flags[start] = (first or SEEN).toByte()
                var area = 0
                var bx0 = x
                var bx1 = x
                var by0 = y
                var by1 = y
                while (sp > 0) {
                    val p = stack[--sp]
                    area++
                    val py = p / w
                    val pxx = p - py * w
                    if (pxx < bx0) bx0 = pxx
                    if (pxx > bx1) bx1 = pxx
                    if (py < by0) by0 = py
                    if (py > by1) by1 = py
                    for (dy in -1..1) {
                        val ny = py + dy
                        if (ny < y0 || ny >= y1) continue
                        for (dx in -1..1) {
                            val nx = pxx + dx
                            if (nx < x0 || nx >= x1) continue
                            val n = ny * w + nx
                            val mark = flags[n].toInt()
                            if (mark and STRICT != 0 && mark and SEEN == 0) {
                                flags[n] = (mark or SEEN).toByte()
                                if (sp == stack.size) stack = stack.copyOf(sp * 2)
                                stack[sp++] = n
                            }
                        }
                    }
                }
                val bw = bx1 - bx0 + 1
                val bh = by1 - by0 + 1
                val ratio = bw / bh.toFloat()
                val compact = area >= 0.18f * bw * bh
                if (area < minArea || max(bw, bh) > maxSide || min(bw, bh) < minSide || ratio < 0.3f || ratio > 3.3f || !compact) continue
                var inner = false
                for (k in 0 until found) {
                    if (bx0 >= boxes[k * 4] - pad && by0 >= boxes[k * 4 + 1] - pad && bx1 <= boxes[k * 4 + 2] + pad && by1 <= boxes[k * 4 + 3] + pad) {
                        inner = true
                        break
                    }
                }
                // Lo que cae dentro de un sello ya aceptado es parte de él y ya está marcado.
                if (inner) continue
                if (found * 4 + 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
                boxes[found * 4] = bx0
                boxes[found * 4 + 1] = by0
                boxes[found * 4 + 2] = bx1
                boxes[found * 4 + 3] = by1
                found++
                for (yy in max(y0, by0 - pad)..min(y1 - 1, by1 + pad)) {
                    for (xx in max(x0, bx0 - pad)..min(x1 - 1, bx1 + pad)) {
                        val n = yy * w + xx
                        val mark = flags[n].toInt()
                        if (mark and SOFT != 0) flags[n] = (mark or SEAL).toByte()
                    }
                }
            }
        }
        return found
    }

    /** Máscara de enfoque suave (sigma 1,5, fuerza 0,3): devuelve nitidez tras ampliar. Los sellos no se tocan. */
    private fun sharpen(lum: ByteArray, flags: ByteArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
        val vw = x1 - x0
        val vh = y1 - y0
        val k = kernel(1.5f)
        val radius = k.size / 2
        val tmp = FloatArray(vw * vh)
        for (y in 0 until vh) {
            val row = (y + y0) * w + x0
            for (x in 0 until vw) {
                var acc = 0f
                for (i in k.indices) {
                    val xx = (x + i - radius).coerceIn(0, vw - 1)
                    acc += (lum[row + xx].toInt() and 255) * k[i]
                }
                tmp[y * vw + x] = acc
            }
        }
        for (y in 0 until vh) {
            val row = (y + y0) * w + x0
            for (x in 0 until vw) {
                if (flags[row + x].toInt() and SEAL != 0) continue
                var acc = 0f
                for (i in k.indices) {
                    val yy = (y + i - radius).coerceIn(0, vh - 1)
                    acc += tmp[yy * vw + x] * k[i]
                }
                val v = lum[row + x].toInt() and 255
                lum[row + x] = (v + 0.3f * (v - acc)).roundToInt().coerceIn(0, 255).toByte()
            }
        }
    }

    /**
     * Tramado Floyd–Steinberg en vaivén: cada punto pasa a negro o a blanco y reparte lo que le
     * falta o le sobra entre sus vecinos. No entran en el reparto los sellos, que van en rojo, ni
     * lo que ya es negro o blanco del todo: así el papel queda limpio hasta el borde mismo del
     * trazo y la tinta cargada, maciza.
     */
    private fun dither(lum: ByteArray, flags: ByteArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, out: IntArray) {
        val vw = x1 - x0
        var cur = IntArray(vw + 2)
        var next = IntArray(vw + 2)
        for (y in y0 until y1) {
            val row = y * w + x0
            val forward = ((y - y0) and 1) == 0
            var k = if (forward) 0 else vw - 1
            val step = if (forward) 1 else -1
            for (n in 0 until vw) {
                val idx = row + k
                val tone = lum[idx].toInt() and 255
                if (flags[idx].toInt() and SEAL != 0) {
                    out[idx] = RED
                } else if (tone == 0) {
                    out[idx] = BLACK
                } else if (tone == 255) {
                    out[idx] = WHITE
                } else {
                    val value = tone + cur[k + 1]
                    val white = value >= 128
                    out[idx] = if (white) WHITE else BLACK
                    val err = if (white) value - 255 else value
                    val e7 = err * 7 / 16
                    val e3 = err * 3 / 16
                    val e5 = err * 5 / 16
                    cur[k + 1 + step] += e7
                    next[k + 1 - step] += e3
                    next[k + 1] += e5
                    next[k + 1 + step] += err - e7 - e3 - e5
                }
                k += step
            }
            val swap = cur
            cur = next
            next = swap
            java.util.Arrays.fill(next, 0)
        }
    }

    // ---------------------------------------------------------------- Color (seis tintas)

    /**
     * Cómo se ven de verdad las seis tintas del panel (aproximado): el blanco no es blanco puro ni
     * el negro negro puro, y los colores salen apagados. Se trama contra estos colores, para que
     * la mezcla de puntos se parezca al original; lo que se envía son los colores puros.
     */
    private val SEEN_INKS = arrayOf(
        intArrayOf(30, 30, 30),
        intArrayOf(222, 222, 222),
        intArrayOf(222, 206, 42),
        intArrayOf(168, 38, 36),
        intArrayOf(44, 78, 160),
        intArrayOf(52, 102, 66),
    )
    private val PURE_INKS = intArrayOf(
        BLACK, WHITE, 0xFFFFFF00.toInt(), RED, 0xFF0000FF.toInt(), 0xFF00FF00.toInt(),
    )

    /** Un 10 % más de contraste y de saturación, como el ajuste que se suele dar a mano. */
    private fun vivid(px: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
        val table = IntArray(256) { v -> ((v - 128) * 1.1f + 128f).roundToInt().coerceIn(0, 255) }
        for (y in y0 until y1) {
            var idx = y * w + x0
            for (x in x0 until x1) {
                val c = px[idx]
                var r = table[(c shr 16) and 255].toFloat()
                var g = table[(c shr 8) and 255].toFloat()
                var b = table[c and 255].toFloat()
                val l = 0.299f * r + 0.587f * g + 0.114f * b
                r = l + (r - l) * 1.1f
                g = l + (g - l) * 1.1f
                b = l + (b - l) * 1.1f
                px[idx] = BLACK or (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
                idx++
            }
        }
    }

    /**
     * Tramado Floyd–Steinberg en vaivén a las seis tintas. La imagen se lleva primero al margen
     * de luz del panel (de su negro a su blanco) y cada punto toma la tinta cuyo aspecto real
     * se le parece más; lo que le falta o le sobra pasa a los vecinos.
     */
    private fun ditherColor(px: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, out: IntArray) {
        val vw = x1 - x0
        if (vw <= 0) return
        val lo = SEEN_INKS[0]
        val hi = SEEN_INKS[1]
        var cur = FloatArray((vw + 2) * 3)
        var next = FloatArray((vw + 2) * 3)
        for (y in y0 until y1) {
            val forward = ((y - y0) and 1) == 0
            var k = if (forward) 0 else vw - 1
            val step = if (forward) 1 else -1
            for (n in 0 until vw) {
                val idx = y * w + x0 + k
                val c = px[idx]
                val e = (k + 1) * 3
                val sr = (c shr 16) and 255
                val sg = (c shr 8) and 255
                val sb = c and 255
                val r = (lo[0] + sr * (hi[0] - lo[0]) / 255f + cur[e]).coerceIn(-40f, 295f)
                val g = (lo[1] + sg * (hi[1] - lo[1]) / 255f + cur[e + 1]).coerceIn(-40f, 295f)
                val b = (lo[2] + sb * (hi[2] - lo[2]) / 255f + cur[e + 2]).coerceIn(-40f, 295f)
                // Un punto casi gris se hace solo con negro y blanco: así los grises, las sombras y el
                // cielo nublado no se llenan de puntos de colores.
                val neutral = max(sr, max(sg, sb)) - min(sr, min(sg, sb)) < 24
                val inks = if (neutral) 2 else SEEN_INKS.size
                var best = 0
                var bestD = Float.MAX_VALUE
                for (i in 0 until inks) {
                    val ink = SEEN_INKS[i]
                    val dr = r - ink[0]
                    val dg = g - ink[1]
                    val db = b - ink[2]
                    val d = 2f * dr * dr + 4f * dg * dg + 3f * db * db
                    if (d < bestD) {
                        bestD = d
                        best = i
                    }
                }
                out[idx] = PURE_INKS[best]
                val ink = SEEN_INKS[best]
                val er = r - ink[0]
                val eg = g - ink[1]
                val eb = b - ink[2]
                val a = (k + 1 + step) * 3
                val bl = (k + 1 - step) * 3
                cur[a] += er * 7f / 16f
                cur[a + 1] += eg * 7f / 16f
                cur[a + 2] += eb * 7f / 16f
                next[bl] += er * 3f / 16f
                next[bl + 1] += eg * 3f / 16f
                next[bl + 2] += eb * 3f / 16f
                next[e] += er * 5f / 16f
                next[e + 1] += eg * 5f / 16f
                next[e + 2] += eb * 5f / 16f
                next[a] += er / 16f
                next[a + 1] += eg / 16f
                next[a + 2] += eb / 16f
                k += step
            }
            val swap = cur
            cur = next
            next = swap
            java.util.Arrays.fill(next, 0f)
        }
    }

    /**
     * Tamaño con el que una imagen llena el panel entero, sin márgenes (recortando lo que sobre).
     * Para fotos y pósters en color, que no tienen papel alrededor que respetar.
     */
    fun coverSize(scan: InkScan, spec: InkSpec, w: Int, h: Int): Float {
        val box = effectiveBox(scan, spec)
        val cw = max(1f, box.width * scan.width)
        val ch = max(1f, box.height * scan.height)
        val fit = min(w / cw, h / ch)
        val cover = max(w / cw, h / ch)
        return (cover / fit).coerceIn(1f, 2.5f)
    }

    /**
     * ¿Es una imagen en color? Al menos una quinta parte de sus puntos claramente saturados. Sirve
     * para sugerir el modo adecuado al abrir la preparación.
     */
    fun colorful(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        val row = IntArray(w)
        var vivid = 0
        var n = 0
        var y = 0
        val stepY = max(1, h / 60)
        val stepX = max(1, w / 60)
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val c = row[x]
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                // Saturación relativa: el papel envejecido es beige pero apagado; un póster o una
                // foto en color tienen zonas de color franco, aunque sean oscuras.
                val top = max(r, max(g, b))
                if (top > 40 && (top - min(r, min(g, b))) > top * 0.45f) vivid++
                n++
                x += stepX
            }
            y += stepY
        }
        return n > 0 && vivid >= n / 5
    }

    private fun effectiveBox(scan: InkScan, spec: InkSpec): Area {
        val manual = spec.crop
        return (manual ?: if (spec.autoCrop) scan.box else Area.FULL).sane()
    }

    /** Zona en píxeles (sin incluir el final) que ocupa un recorte en una imagen de w por h. */
    private fun pixels(box: Area, w: Int, h: Int): Rect {
        val l = (box.left * w).toInt().coerceIn(0, w - 1)
        val t = (box.top * h).toInt().coerceIn(0, h - 1)
        val r = ceil(box.right * w).toInt().coerceIn(l + 1, w)
        val b = ceil(box.bottom * h).toInt().coerceIn(t + 1, h)
        return Rect(l, t, r, b)
    }

    /**
     * Examina la obra a tamaño reducido: dónde está dentro de la foto, cuánta tinta lleva y qué
     * gamma le va. Con crop se mide dentro de ese recorte (el detectado se devuelve igualmente).
     */
    fun scan(file: File, crop: Area? = null): InkScan? {
        val size = Renderer.bounds(file) ?: return null
        val small = Renderer.preview(file, 420) ?: return null
        val result = scan(small, size.first, size.second, crop)
        small.recycle()
        return result
    }

    /** Lo mismo a partir de una copia reducida ya abierta; fullWidth y fullHeight son los del original. */
    fun scan(image: Bitmap, fullWidth: Int, fullHeight: Int, crop: Area? = null): InkScan {
        var work = image
        val side = max(image.width, image.height)
        if (side > 840) {
            val k = 640f / side
            work = Bitmap.createScaledBitmap(
                image,
                max(1, (image.width * k).roundToInt()),
                max(1, (image.height * k).roundToInt()),
                true,
            )
        }
        val w = work.width
        val h = work.height
        val px = IntArray(w * h)
        work.getPixels(px, 0, w, 0, 0, w, h)
        if (work != image) work.recycle()
        val found = detect(px, w, h)
        val area = pixels((crop ?: found).sane(), w, h)
        val lum = ByteArray(w * h)
        java.util.Arrays.fill(lum, (-1).toByte())
        val flags = ByteArray(w * h)
        clean(px, w, area.left, area.top, area.right, area.bottom, true, lum, flags)
        val table = curve(blackPoint(lum, w, area.left, area.top, area.right, area.bottom), 238, 1f)
        var dark = 0L
        var total = 0L
        var weighted = 0.0
        for (y in area.top until area.bottom) {
            var rowDark = 0
            var idx = y * w + area.left
            for (x in area.left until area.right) {
                if (table[lum[idx].toInt() and 255] < 128) rowDark++
                idx++
            }
            dark += rowDark
            total += area.width()
            weighted += rowDark * ((y - area.top + 0.5) / area.height())
        }
        val density = if (total == 0L) 0f else dark / total.toFloat()
        // Mucho trazo grueso pide poca gamma; trazo fino y escaso, más, para que no quede pálido.
        val gamma = 1.6f - ((density - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.45f
        val weightY = if (dark == 0L) 0.5f else (weighted / dark).toFloat()
        return InkScan(fullWidth, fullHeight, found, density, gamma, weightY)
    }

    /**
     * Dónde cae la obra en un panel de w por h píxeles: [x, y, ancho, alto, escala, holgura
     * horizontal, holgura vertical]. La escala es respecto al original: por encima de 1 hay que
     * ampliarlo. La holgura es el sitio que sobra (o, en negativo, lo que la obra se sale) y por
     * el que la mueven ax y ay.
     */
    fun layout(scan: InkScan, spec: InkSpec, w: Int, h: Int): FloatArray {
        val box = effectiveBox(scan, spec)
        val cw = max(1f, box.width * scan.width)
        val ch = max(1f, box.height * scan.height)
        val margin = spec.margin.coerceIn(0f, 0.1f)
        val usable = h * (1f - 2f * margin)
        val scale = min(w / cw, usable / ch) * spec.size.coerceIn(0.4f, 4f)
        val aw = cw * scale
        val ah = ch * scale
        val ax = spec.ax.coerceIn(0f, 1f)
        val ay = spec.ay.coerceIn(0f, 1f)
        val slackX = w - aw
        // Si la obra cabe, se mueve entre los márgenes; si sangra, por todo el alto del panel.
        val bleeds = ah > usable + 0.5f
        val slackY = if (bleeds) h - ah else usable - ah
        val ox = slackX * ax
        val oy = if (bleeds) slackY * ay else h * margin + slackY * ay
        return floatArrayOf(ox, oy, aw, ah, scale, slackX, slackY)
    }

    /** Parte del ancho del panel que queda en blanco con la obra entera (tamaño 1). */
    fun blankAtFit(scan: InkScan, spec: InkSpec, w: Int, h: Int): Float {
        val place = layout(scan, spec.copy(size = 1f), w, h)
        return (1f - place[2] / w).coerceIn(0f, 1f)
    }

    /**
     * Propuesta para una obra mucho más estrecha que el panel: ampliarla hasta que ocupe buena
     * parte del ancho y enseñar su parte con más peso, en vez de dejar medio panel vacío.
     * Devuelve el tamaño y la posición vertical, o null si la obra ya llena lo suficiente.
     */
    fun fillProposal(scan: InkScan, spec: InkSpec, w: Int, h: Int): Pair<Float, Float>? {
        val blank = blankAtFit(scan, spec, w, h)
        if (blank <= 0.45f) return null
        // Que ocupe dos tercios del ancho, sin enseñar menos de la mitad de su alto.
        val size = min((2f / 3f) / (1f - blank), 2f)
        val visible = 1f / size
        val ay = if (visible >= 1f) 0.5f else ((scan.weightY - visible / 2f) / (1f - visible)).coerceIn(0f, 1f)
        return Pair(size, ay)
    }

    /**
     * Prepara la obra para un panel de w por h píxeles. Con dither sale ya tramada a la paleta
     * (lo que se envía); sin él, en tonos continuos, que es lo que conviene enseñar reducido en
     * pantalla. La zona fuera de la obra queda en blanco puro. Con cached (una copia reducida de
     * toda la imagen, ya abierta) no se vuelve a leer el fichero: sirve para la vista previa.
     */
    fun render(
        file: File,
        scan: InkScan,
        spec: InkSpec,
        w: Int,
        h: Int,
        dither: Boolean,
        cached: Bitmap? = null,
    ): InkResult? {
        val box = effectiveBox(scan, spec)
        val place = layout(scan, spec, w, h)
        val ox = place[0]
        val oy = place[1]
        val aw = place[2]
        val ah = place[3]
        val scale = place[4]

        val placed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(placed)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val target = RectF(ox, oy, ox + aw, oy + ah)
        if (cached != null) {
            canvas.drawBitmap(cached, pixels(box, cached.width, cached.height), target, paint)
        } else {
            // Del original se decodifica solo la obra, y no más grande de lo que hace falta.
            val region = pixels(box, scan.width, scan.height)
            var sample = 1
            while (region.width() / (sample * 2) >= aw) sample *= 2
            while ((region.width() / sample).toLong() * (region.height() / sample) > 12_000_000L) sample *= 2
            val src = Renderer.region(file, region, sample)
            if (src == null) {
                placed.recycle()
                return null
            }
            canvas.drawBitmap(src, null, target, paint)
            src.recycle()
        }
        val px = IntArray(w * h)
        placed.getPixels(px, 0, w, 0, 0, w, h)
        placed.recycle()

        val x0 = floor(ox).toInt().coerceIn(0, w)
        val y0 = floor(oy).toInt().coerceIn(0, h)
        val x1 = ceil(ox + aw).toInt().coerceIn(x0, w)
        val y1 = ceil(oy + ah).toInt().coerceIn(y0, h)
        if (spec.isColor) {
            // Color: sin papel que blanquear ni sellos; se aviva si se pide y se trama a las seis tintas.
            if (spec.vivid) vivid(px, w, x0, y0, x1, y1)
            val out = IntArray(w * h)
            java.util.Arrays.fill(out, WHITE)
            if (dither) {
                ditherColor(px, w, x0, y0, x1, y1, out)
            } else {
                for (y in y0 until y1) System.arraycopy(px, y * w + x0, out, y * w + x0, x1 - x0)
            }
            val blankColor = 1f - (x1 - x0) / w.toFloat()
            return InkResult(Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888), 0f, scale, 0, blankColor)
        }
        val lum = ByteArray(w * h)
        java.util.Arrays.fill(lum, (-1).toByte())
        val flags = ByteArray(w * h)
        clean(px, w, x0, y0, x1, y1, spec.paperWhite, lum, flags)

        val gamma = if (spec.gamma > 0f) spec.gamma.coerceIn(0.8f, 2.2f) else scan.gamma
        val table = curve(blackPoint(lum, w, x0, y0, x1, y1), spec.white, gamma)
        val seals = if (spec.mode == FrameGroup.MODE_INK && spec.seals) markSeals(flags, w, x0, y0, x1, y1) else 0
        for (y in y0 until y1) {
            var idx = y * w + x0
            for (x in x0 until x1) {
                lum[idx] = table[lum[idx].toInt() and 255].toByte()
                idx++
            }
        }
        // Solo si hubo que ampliar el original; con cached la escala no dice nada de la definitiva.
        val upscale = scale
        if (cached == null && upscale > 1.03f && x1 > x0 && y1 > y0) sharpen(lum, flags, w, x0, y0, x1, y1)

        java.util.Arrays.fill(px, WHITE)
        if (dither) {
            dither(lum, flags, w, x0, y0, x1, y1, px)
        } else {
            for (y in y0 until y1) {
                var idx = y * w + x0
                for (x in x0 until x1) {
                    if (flags[idx].toInt() and SEAL != 0) {
                        px[idx] = RED
                    } else {
                        val v = lum[idx].toInt() and 255
                        px[idx] = BLACK or (v shl 16) or (v shl 8) or v
                    }
                    idx++
                }
            }
        }
        val blank = 1f - (x1 - x0) / w.toFloat()
        return InkResult(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), gamma, upscale, seals, blank)
    }

    /** PNG de la imagen preparada: sin pérdida, para que ningún punto cambie de color. */
    fun png(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        return stream.toByteArray()
    }

    // ---------------------------------------------------------------- Imágenes ya preparadas

    /** Sin ajuste de imagen: lo que corresponde a una imagen ya preparada. */
    val NEUTRAL = Look(1f, 1f, 0f)

    /** Nota que acompaña a una imagen preparada: para qué panel se hizo y con qué ajustes. */
    fun noteFile(file: File): File = File(file.path + ".ink")

    /**
     * Solo en color: la misma imagen, a tamaño completo y en tonos continuos (JPEG). Es lo que se
     * envía a un cuadro sin envío exacto, que hará él el tramado: un JPEG ya tramado se vería mal.
     */
    fun toneFile(file: File): File = File(file.path + ".ct")

    /** Vista reducida y en tonos continuos de una imagen preparada, para enseñarla en la app. */
    fun previewFile(file: File): File = File(file.path + ".pv")

    /** Lo que conviene enseñar en pantalla de una imagen: su vista reducida si la tiene, o ella misma. */
    fun shown(file: File): File {
        val preview = previewFile(file)
        return if (preview.exists()) preview else file
    }

    /** Marcada como preparada. Consulta inmediata: no abre la imagen. */
    fun marked(file: File): Boolean = noteFile(file).exists()

    fun note(file: File): JSONObject? {
        return try {
            val f = noteFile(file)
            if (f.exists()) JSONObject(f.readText()) else null
        } catch (e: Exception) {
            null
        }
    }

    /** Copia junto a "to" la nota y la vista reducida de "from", si las tiene. */
    fun copyNotes(from: File, to: File) {
        try {
            if (noteFile(from).exists()) noteFile(from).copyTo(noteFile(to), overwrite = true)
            if (previewFile(from).exists()) previewFile(from).copyTo(previewFile(to), overwrite = true)
            if (toneFile(from).exists()) toneFile(from).copyTo(toneFile(to), overwrite = true)
        } catch (e: Exception) {
            // Sin nota, la imagen se sigue reconociendo como preparada al enviarla (mirando sus colores).
        }
    }

    fun deleteNotes(file: File) {
        noteFile(file).delete()
        previewFile(file).delete()
        toneFile(file).delete()
    }

    private val analysed = ConcurrentHashMap<String, Boolean>()

    /** ¿Es un PNG? Se mira su cabecera, no su nombre. */
    fun isPng(file: File): Boolean {
        return try {
            file.inputStream().use { input ->
                val head = ByteArray(8)
                input.read(head) == 8 && head[0] == 0x89.toByte() && head[1] == 'P'.code.toByte() &&
                    head[2] == 'N'.code.toByte() && head[3] == 'G'.code.toByte()
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * ¿Tiene la imagen solo colores puros del panel? Se abre entera (es la única forma fiable) y
     * se mira una de cada cinco filas. Solo vale para imágenes sin pérdida: un JPEG nunca los
     * conserva. Si además se pide reduce, devuelve por él una copia a la cuarta parte.
     */
    private fun pure(file: File, reduce: ((Bitmap) -> Unit)?): Boolean {
        if (!isPng(file)) return false
        val bitmap = try {
            BitmapFactory.decodeFile(file.path)
        } catch (e: Throwable) {
            null
        } ?: return false
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        var ok = true
        var y = 0
        while (ok && y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (c in row) {
                if (c != BLACK && c != WHITE && c != RED && !PANEL.contains(c)) {
                    ok = false
                    break
                }
            }
            y += 5
        }
        if (ok && reduce != null && w >= 8 && h >= 8) {
            // Dos mitades seguidas promedian bien el tramado; reducir de golpe lo dejaría a puntos.
            val half = Bitmap.createScaledBitmap(bitmap, w / 2, h / 2, true)
            val quarter = Bitmap.createScaledBitmap(half, max(1, w / 4), max(1, h / 4), true)
            if (half != quarter) half.recycle()
            reduce(quarter)
            quarter.recycle()
        }
        bitmap.recycle()
        return ok
    }

    /**
     * ¿Es una imagen ya preparada para un panel? Lo son las que prepara la app (llevan su nota) y
     * también cualquier PNG cuyos puntos sean todos colores puros del panel, venga de donde venga.
     * Puede tener que abrir la imagen: no llamar desde el hilo de la pantalla.
     */
    fun isPrepared(file: File): Boolean {
        if (marked(file)) return true
        val key = file.path + "|" + file.length() + "|" + file.lastModified()
        val known = analysed[key]
        if (known != null) return known
        val result = pure(file, null)
        if (analysed.size > 300) analysed.clear()
        analysed[key] = result
        return result
    }

    /**
     * Reconoce una imagen preparada fuera de la app (un PNG de colores puros) y le pone su nota y
     * su vista reducida, para tratarla desde entonces como las propias. Devuelve si lo es.
     */
    fun adopt(file: File): Boolean {
        if (marked(file)) return true
        var preview: ByteArray? = null
        val ok = pure(file) { small -> preview = jpeg(small, 90) }
        if (!ok) return false
        val size = Renderer.bounds(file)
        try {
            val made = preview
            if (made != null) previewFile(file).writeBytes(made)
            val o = JSONObject()
            o.put("w", size?.first ?: 0)
            o.put("h", size?.second ?: 0)
            o.put("external", true)
            noteFile(file).writeText(o.toString())
        } catch (e: Exception) {
            return true
        }
        return true
    }

    /** La imagen está preparada y mide justo lo que el panel: se le puede enviar sin tocar nada. */
    fun exactFor(file: File, w: Int, h: Int): Boolean {
        val size = Renderer.bounds(file) ?: return false
        return size.first == w && size.second == h && isPrepared(file)
    }

    fun jpeg(bitmap: Bitmap, quality: Int): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        return stream.toByteArray()
    }

    /**
     * Lo que viaja al cuadro de una imagen preparada cuando va como JPEG, que es lo único que
     * admite su subida normal: calidad máxima, sin reescalar y sin ajustes. No es idéntico al
     * original: el codificador del sistema guarda el color a media resolución, y el borde de lo
     * rojo pierde nitidez (el negro y el blanco no cambian). Si sale demasiado grande para
     * subirlo con seguridad, se baja la calidad lo mínimo. Devuelve los bytes y la calidad usada.
     */
    fun transport(bitmap: Bitmap, maxBytes: Int = 4_000_000): Pair<ByteArray, Int> {
        var best = Pair(jpeg(bitmap, 100), 100)
        for (quality in intArrayOf(98, 96, 94)) {
            if (best.first.size <= maxBytes) break
            best = Pair(jpeg(bitmap, quality), quality)
        }
        return best
    }

    fun transport(file: File, maxBytes: Int = 4_000_000): Pair<ByteArray, Int>? {
        val bitmap = try {
            BitmapFactory.decodeFile(file.path)
        } catch (e: Throwable) {
            null
        } ?: return null
        val out = transport(bitmap, maxBytes)
        bitmap.recycle()
        return out
    }

    // ---------------------------------------------------------------- Identificar

    /**
     * Tarjeta para reconocer un cuadro en la pared: un número grande, su nombre y dónde está dado
     * de alta. La franja roja de arriba deja ver de un vistazo que el cuadro ha repintado.
     */
    fun numberCard(number: Int, name: String, place: String, w: Int, h: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val side = min(w, h).toFloat()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, w.toFloat(), h * 0.025f, paint)

        paint.color = Color.BLACK
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        val digits = number.toString()
        paint.textSize = side * 0.62f
        while (paint.measureText(digits) > w * 0.8f && paint.textSize > 20f) paint.textSize *= 0.9f
        val baseline = h * 0.5f + paint.textSize * 0.3f
        canvas.drawText(digits, w / 2f, baseline, paint)

        paint.typeface = Typeface.DEFAULT
        val shownName = if (name.length > 40) name.take(39) + "…" else name
        paint.textSize = side * 0.075f
        while (paint.measureText(shownName) > w * 0.88f && paint.textSize > 5f) paint.textSize *= 0.9f
        val nameY = baseline + side * 0.17f
        canvas.drawText(shownName, w / 2f, nameY, paint)
        if (place.isNotBlank()) {
            val shownPlace = if (place.length > 48) place.take(47) + "…" else place
            paint.textSize = side * 0.05f
            while (paint.measureText(shownPlace) > w * 0.88f && paint.textSize > 5f) paint.textSize *= 0.9f
            canvas.drawText(shownPlace, w / 2f, nameY + side * 0.09f, paint)
        }
        return bitmap
    }
}
