package app.cuadrosvivos.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Pending
import app.cuadrosvivos.ai.SplitInfo
import app.cuadrosvivos.ai.TrayItem
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Layout
import app.cuadrosvivos.data.Scene
import app.cuadrosvivos.data.SceneEntry
import app.cuadrosvivos.data.Schedule
import app.cuadrosvivos.data.Schedules
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Ink
import app.cuadrosvivos.engine.Look
import app.cuadrosvivos.engine.Looks
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.engine.Scheduler
import app.cuadrosvivos.frame.History
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.update.SelfUpdate
import app.cuadrosvivos.update.UpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Se incrementa cada vez que la app vuelve a primer plano, para volver a buscar actualizaciones. */
val resumeTick = mutableIntStateOf(0)

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShared(intent)
    }

    /** Imágenes compartidas desde otra app: se guardan en la biblioteca y se abre la primera. */
    private fun handleShared(intent: Intent?) {
        if (intent == null) return
        val uris = ArrayList<Uri>()
        if (intent.action == Intent.ACTION_SEND) {
            val one = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (one != null) uris.add(one)
        } else if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val many = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (many != null) uris.addAll(many)
        }
        if (uris.isEmpty()) return
        // Para no volver a importarlas si Android recrea la pantalla con el mismo intent.
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(Intent.EXTRA_STREAM)

        val ctx = applicationContext
        Wall.status = "Recibiendo ${uris.size} imagen(es)…"
        lifecycleScope.launch(Dispatchers.IO) {
            var first: TrayItem? = null
            var added = 0
            for (uri in uris) {
                try {
                    val input = contentResolver.openInputStream(uri) ?: continue
                    val file = input.use { Gallery.addStream(ctx, it, "Compartida") }
                    if (Renderer.bounds(file) == null) {
                        Gallery.delete(ctx, file)
                        continue
                    }
                    added++
                    // Un PNG ya preparado para tinta fuera de la app se reconoce y se tratará como tal.
                    Ink.adopt(file)
                    if (first == null) {
                        first = TrayItem(id = file.path, thumb = Ink.shown(file), full = file, candidate = null, label = "Compartida")
                    }
                } catch (e: Exception) {
                    Store.log(ctx, "No se pudo recibir una imagen compartida: ${e.message}")
                }
            }
            // Lo que ve la pantalla se cambia en el hilo principal. Escrito desde este otro hilo
            // justo mientras la pantalla se compone por primera vez (la app arranca al compartir),
            // el aviso del cambio puede perderse y la ficha de la imagen no llegar a abrirse.
            withContext(Dispatchers.Main) {
                Wall.error = added == 0
                Wall.status = if (added == 0) {
                    "No se pudo recibir la imagen compartida."
                } else {
                    "$added imagen(es) añadidas a la biblioteca. Elige en qué cuadro ponerla."
                }
                Wall.segment = 1
                Wall.tick = Wall.tick + 1
                Wall.incoming = first
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Scheduler.ensure(applicationContext)
        Looks.load(applicationContext)
        handleShared(intent)
        // Modo demostración para las capturas automáticas; solo en emulador.
        val demo = intent?.getStringExtra("demo")
        if (demo != null && Demo.isEmulator()) {
            val hosts = (intent?.getStringExtra("demoHosts") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
            Demo.apply(applicationContext, demo, hosts)
        }
        setContent {
            AppTheme {
                Root()
            }
        }
    }
}

/** Estado de la pared fuera de la composición: sobrevive a entrar y salir de la configuración. */
object Wall {
    var text by mutableStateOf("")
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var results by mutableStateOf(listOf<TrayItem>())
    var pending by mutableStateOf(mapOf<String, Pending>())
    var segment by mutableIntStateOf(0)
    var tick by mutableIntStateOf(0)
    /** El último mensaje de estado es un error. */
    var error by mutableStateOf(false)
    /** Cuadro al que se está enviando ahora mismo. */
    var activeFrames by mutableStateOf(setOf<String>())
    /** Tarea en curso, para poder cancelarla. */
    var job: Job? = null
    /** Descarga en segundo plano de las candidatas a resolución completa. */
    var prefetch: Job? = null
    /** Imágenes leídas de los propios cuadros (las puestas con la app de BLOOMIN8). */
    var deviceItems by mutableStateOf(listOf<TrayItem>())
    /** Pantalla que debe abrirse en el modo demostración de las capturas automáticas. */
    var demo: String? = null
    /** Imagen recién compartida desde otra app, para abrir su ficha. */
    var incoming by mutableStateOf<TrayItem?>(null)
}

/** Una obra que se está preparando para tinta: su ficha, su fichero ya descargado y el cuadro de partida. */
class PrepTarget(val item: TrayItem, val file: File, val frame: Frame)

@Composable
fun Root() {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(Store.load(ctx)) }
    var showSettings by remember { mutableStateOf(Wall.demo == "settings" || Wall.demo == "rooms") }

    val change: ((Config) -> Config) -> Unit = { transform ->
        config = Store.update(ctx, transform)
    }
    val reload: () -> Unit = {
        config = Store.load(ctx)
        Wall.tick = Wall.tick + 1
    }

    if (showSettings) {
        BackHandler {
            showSettings = false
            reload()
        }
        SettingsScreen(ctx, config, change, reload) {
            showSettings = false
            reload()
        }
    } else {
        WallScreen(ctx, scope, config, reload) { showSettings = true }
    }
}

// ---------------------------------------------------------------- Configuración

@Composable
fun SettingsScreen(
    ctx: Context,
    config: Config,
    change: ((Config) -> Config) -> Unit,
    reload: () -> Unit,
    onBack: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(if (config.frames.isEmpty()) 0 else if (Wall.demo == "rooms") 1 else 2) }
    val titles = listOf("Cuadros", "Casa", "Ajustes", "Log")
    Scaffold { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("← Volver") }
                Text("Configuración", style = MaterialTheme.typography.titleMedium)
            }
            TabRow(selectedTabIndex = tab) {
                titles.forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                }
            }
            when (tab) {
                0 -> FramesTab(ctx, config, change, reload)
                1 -> RoomsTab(ctx, config, change, reload)
                2 -> SettingsTab(config, change)
                else -> LogTab(ctx)
            }
        }
    }
}

// ---------------------------------------------------------------- Pared

@Composable
fun WallScreen(
    ctx: Context,
    scope: CoroutineScope,
    config: Config,
    reload: () -> Unit,
    onSettings: () -> Unit,
) {
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateStatus by remember { mutableStateOf("") }
    LaunchedEffect(resumeTick.intValue) { update = SelfUpdate.check(ctx) }

    var dragItem by remember { mutableStateOf<TrayItem?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    val frameBounds = remember { mutableStateMapOf<String, Rect>() }
    var openItem by remember { mutableStateOf<TrayItem?>(null) }
    var adjustFrameId by remember { mutableStateOf<String?>(null) }
    var askSceneName by remember { mutableStateOf(false) }
    // Cuadros cuya imagen pendiente entra en la escena que se va a guardar (null: todos).
    var sceneFrames by remember { mutableStateOf<Set<String>?>(null) }
    // La escena se guarda con lo que muestran ahora los cuadros, no con lo pendiente.
    var sceneFromShown by remember { mutableStateOf(false) }
    // Gestión de escenas: la que se renombra y el diálogo de crear una nueva.
    var renaming by remember { mutableStateOf<Scene?>(null) }
    var creatingScene by remember { mutableStateOf(false) }
    // Pared plegada a una franja mientras se recorren los resultados.
    var wallCompact by remember { mutableStateOf(false) }
    val trayScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -6f && !wallCompact) wallCompact = true
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // Ya arriba del todo y se sigue tirando hacia abajo: vuelve la pared en grande.
                if (available.y > 6f && wallCompact) wallCompact = false
                return Offset.Zero
            }
        }
    }
    var gallery by remember { mutableStateOf(Gallery.list(ctx)) }
    var scenes by remember { mutableStateOf(Scenes.list(ctx)) }
    var schedules by remember { mutableStateOf(Schedules.load(ctx)) }
    var sheetFrameId by remember { mutableStateOf<String?>(null) }
    var scheduleScene by remember { mutableStateOf<Scene?>(null) }
    var prep by remember { mutableStateOf<PrepTarget?>(null) }

    // Imágenes llegadas desde otra app: se refresca la biblioteca. La ficha de la primera queda
    // abierta mientras Wall.incoming siga puesta, también si Android recrea la pantalla entonces.
    LaunchedEffect(Wall.tick) { gallery = Gallery.list(ctx) }
    LaunchedEffect(scenes) { ImageFacts.learnFiles(ctx, scenes.flatMap { s -> s.entries.map { it.file } }) }
    // Lo ya traído de los cuadros sigue ahí al volver a abrir la app, sin despertarlos.
    LaunchedEffect(Unit) {
        if (Wall.deviceItems.isEmpty()) {
            val stored = withContext(Dispatchers.IO) { Assistant.storedFrameImages(ctx) }
            if (Wall.deviceItems.isEmpty()) Wall.deviceItems = stored
        }
    }
    val closeItem: () -> Unit = {
        openItem = null
        Wall.incoming = null
    }

    LaunchedEffect(Unit) {
        val target = config.frames.firstOrNull { it.id == "demo-l" }?.id
        when (Wall.demo) {
            "sheet" -> sheetFrameId = target
            "adjust", "split" -> adjustFrameId = target
            "prep" -> {
                val sample = gallery.firstOrNull { it.label.startsWith(Demo.INK_LABEL) }
                val frame = config.frames.firstOrNull { it.id == target }
                if (sample != null && frame != null) {
                    val item = TrayItem(id = sample.file.path, thumb = sample.file, full = sample.file, candidate = null, label = sample.label)
                    prep = PrepTarget(item, sample.file, frame)
                }
            }
        }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    // Mientras hay una tarea en curso la pantalla no se apaga: con ella apagada Android frena el
    // Bluetooth y las esperas, y despertar un cuadro puede alargarse minutos.
    val rootView = LocalView.current
    val working = Wall.busy
    DisposableEffect(working) {
        rootView.keepScreenOn = working
        onDispose { rootView.keepScreenOn = false }
    }
    // Con el teclado abierto para buscar en la biblioteca no queda sitio para los resultados:
    // mientras se escribe, la pared se recoge y la bandeja ocupa su lugar.
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val keyboardOpen by remember(imeInsets, density) { derivedStateOf { imeInsets.getBottom(density) > 0 } }
    val searching = Wall.segment == 1 && keyboardOpen
    LaunchedEffect(searching) {
        // Los cuadros dejan de estar en pantalla: no deben recibir lo que se suelte donde estaban.
        if (searching) frameBounds.clear()
    }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var libQuery by remember { mutableStateOf("") }
    // Filtros de las imágenes: por resolución (resultados y biblioteca) y por modo especial (biblioteca).
    var qualityFilter by remember { mutableStateOf<Quality?>(null) }
    var modeFilter by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var rotationPaths by remember { mutableStateOf<List<String>?>(null) }

    // Lanza una tarea larga en el ámbito de la app; una sola a la vez.
    val launchTask: (suspend () -> Unit) -> Unit = { block ->
        if (Wall.busy) {
            Wall.status = "Hay una tarea en curso. Espera a que termine o pulsa Cancelar."
        } else {
            Wall.busy = true
            Wall.error = false
            Wall.job = scope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    Wall.status = "Cancelado."
                    throw e
                } catch (e: Exception) {
                    Wall.error = true
                    Wall.status = "Error: ${(e.message ?: "desconocido").take(220)}"
                    Store.log(ctx, "Error: ${e.message}")
                } finally {
                    // Siempre se libera, también si la tarea se cancela o la pantalla se recrea.
                    Wall.busy = false
                    Wall.activeFrames = emptySet()
                    gallery = Gallery.list(ctx)
                }
            }
        }
    }

    val assign: (TrayItem, Frame) -> Unit = { item, frame ->
        launchTask {
            Wall.status = "Preparando imagen para ${frame.name}…"
            val file = Assistant.ensureFull(ctx, item, frame)
            if (file == null) {
                Wall.error = true
                Wall.status = Assistant.downloadFailure()
            } else {
                val ready = item.copy(full = file)
                Wall.results = Wall.results.map { if (it.id == ready.id) ready else it }
                Wall.pending = Wall.pending + Pair(frame.id, Assistant.pendingOf(ready, file))
                val made = if (Ink.marked(file)) Renderer.bounds(file) else null
                Wall.status = if (made == null) {
                    "Pendiente en ${frame.name}. Toca el cuadro para ajustar el encuadre y pulsa Enviar."
                } else if (made.first == frame.targetWidth && made.second == frame.targetHeight) {
                    "Pendiente en ${frame.name}. Está preparada para tinta: se enviará tal cual. Pulsa Enviar."
                } else {
                    "Pendiente en ${frame.name}, pero se preparó para un panel de ${made.first}x${made.second}: aquí se " +
                        "reescalará y perderá la tinta pura. Mejor prepárala de nuevo para este cuadro."
                }
            }
        }
    }

    val submit: (String) -> Unit = { spoken ->
        if (spoken.isNotBlank()) {
            keyboard?.hide()
            launchTask {
                val scene = Scenes.match(ctx, spoken)
                if (scene != null) {
                    Wall.status = "Aplicando la escena «${scene.name}»…"
                    val result = Assistant.send(ctx, Assistant.scenePendings(config, scene)) { Wall.status = it }
                    Wall.status = result.first
                    reload()
                } else {
                    Wall.status = "Interpretando la orden…"
                    Assistant.clearCache(ctx)
                    val order = Assistant.interpret(ctx, spoken)
                    val items = Assistant.gather(ctx, order) { Wall.status = it }
                    Wall.results = items
                    Wall.segment = 0
                    // Si la orden no dice cuadros, no se rellena ninguno: se arrastran a mano.
                    val auto = if (order.chosen) Assistant.autoAssign(ctx, order, items) { Wall.status = it } else emptyMap()
                    Wall.pending = Wall.pending + auto
                    Wall.results = items.map { i -> auto.values.firstOrNull { it.item.id == i.id }?.item ?: i }
                    // El resto de candidatas se bajan en segundo plano para verlas nítidas en el carrusel.
                    Wall.prefetch?.cancel()
                    val target = config.frames.getOrNull(order.frames.firstOrNull() ?: 0)
                    if (target != null && order.mode == "search") {
                        Wall.prefetch = scope.launch {
                            try {
                                Assistant.prefetch(ctx, Wall.results, target, 8) { ready ->
                                    Wall.results = Wall.results.map { if (it.id == ready.id) ready else it }
                                }
                            } catch (e: Exception) {
                                // cancelada o sin red: se quedan las miniaturas
                            }
                        }
                    }
                    Wall.status = if (!order.chosen) {
                        "Resultados listos. Arrastra a cada cuadro la que quieras (o di «en los dos grandes» para que los rellene)."
                    } else if (auto.isEmpty()) {
                        "Arrastra una imagen a un cuadro."
                    } else {
                        "Propuesta lista. Arrastra otra imagen si prefieres, toca un cuadro para encuadrar y pulsa Enviar."
                    }
                }
            }
        }
    }

    // Envía lo pendiente de esos cuadros (null: de todos).
    val sendSome: (Set<String>?) -> Unit = { only ->
        launchTask {
            val list = ArrayList<Pair<Frame, Pending>>()
            for (f in config.frames) {
                val p = Wall.pending[f.id]
                if (p != null && (only == null || only.contains(f.id))) list.add(Pair(f, p))
            }
            val result = Assistant.send(ctx, list, { Wall.activeFrames = it }) { Wall.status = it }
            Wall.pending = Wall.pending - result.second.toSet()
            Wall.error = result.second.size < list.size
            Wall.status = result.first
            reload()
        }
    }

    val sendAll: () -> Unit = { sendSome(null) }

    val zoneActions = ZoneActions(
        send = { ids -> sendSome(ids) },
        scene = { ids ->
            sceneFrames = ids
            sceneFromShown = false
            askSceneName = true
        },
        clear = { ids -> Wall.pending = Wall.pending - ids },
        saveShown = { ids ->
            sceneFrames = ids
            sceneFromShown = true
            askSceneName = true
        },
        refresh = { ids ->
            launchTask {
                val frames = config.ordered().filter { ids.contains(it.id) }
                Wall.status = "Despertando ${frames.size} cuadro(s) para ver qué muestran… (si duermen, hasta minuto y medio)"
                val said = frames.map { Pusher.probe(ctx, it) }
                Wall.tick++
                reload()
                Wall.status = said.joinToString(" · ")
            }
        },
    )

    val sendOne: (Frame) -> Unit = { frame ->
        launchTask {
            val p = Wall.pending[frame.id]
            if (p != null) {
                val result = Assistant.send(ctx, listOf(Pair(frame, p)), { Wall.activeFrames = it }) { Wall.status = it }
                Wall.pending = Wall.pending - result.second.toSet()
                Wall.error = result.second.isEmpty()
                Wall.status = result.first
                reload()
            }
        }
    }

    val applyScene: (Scene) -> Unit = { scene ->
        launchTask {
            Wall.status = "Aplicando la escena «${scene.name}»…"
            val list = Assistant.scenePendings(config, scene)
            val result = Assistant.send(ctx, list, { Wall.activeFrames = it }) { Wall.status = it }
            Wall.error = result.second.size < list.size
            Wall.status = result.first
            reload()
        }
    }

    // Selector de fotos del sistema: en un Pixel enseña también los álbumes de Google Fotos.
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(60),
    ) { uris ->
        if (uris.isNotEmpty()) {
            launchTask {
                Wall.status = "Importando ${uris.size} fotos…"
                val added = Assistant.importUris(ctx, uris)
                gallery = Gallery.list(ctx)
                Wall.segment = 1
                selecting = true
                selected = added.map { it.path }.toSet()
                Wall.status = "${added.size} fotos añadidas y seleccionadas. Pulsa «Rotación» para que los cuadros las vayan cambiando."
            }
        }
    }

    val speech = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!heard.isNullOrBlank()) {
                Wall.text = heard
                submit(heard)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilledTonalIconButton(enabled = !Wall.busy, onClick = {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
                        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "¿Qué pongo en los cuadros?")
                        try {
                            speech.launch(intent)
                        } catch (e: Exception) {
                            Wall.status = "Este móvil no tiene reconocimiento de voz disponible"
                        }
                    }) { Icon(Icons.Filled.Mic, contentDescription = "Dictar la petición") }
                    OutlinedTextField(
                        Wall.text, { Wall.text = it },
                        placeholder = { Text("¿Qué pongo en los cuadros?") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submit(Wall.text) }),
                        trailingIcon = {
                            if (Wall.text.isNotEmpty()) {
                                IconButton(onClick = { Wall.text = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Borrar el texto")
                                }
                            }
                        },
                    )
                    FilledIconButton(
                        enabled = !Wall.busy && Wall.text.isNotBlank(),
                        onClick = { submit(Wall.text) },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar la petición")
                    }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                val pendingUpdate = update
                if (pendingUpdate != null) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            updateStatus.ifBlank { "Hay una versión nueva (compilación ${pendingUpdate.build})" },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = {
                            updateStatus = "Descargando…"
                            scope.launch { updateStatus = SelfUpdate.install(ctx, pendingUpdate) }
                        }) { Text("Actualizar") }
                    }
                }

                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Cuadros Vivos", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Configuración")
                    }
                }

                if (!searching) {
                    // La pared: cada cuadro con lo que muestra o lo que tiene pendiente, por zonas.
                    WallCarousel(
                        ctx = ctx,
                        config = config,
                        pending = Wall.pending,
                        active = Wall.activeFrames,
                        tick = Wall.tick,
                        dragging = dragItem != null,
                        dragPos = dragPos,
                        frameBounds = frameBounds,
                        onTap = { sheetFrameId = it },
                        compact = wallCompact,
                        busy = Wall.busy,
                        actions = zoneActions,
                        onExpand = { wallCompact = false },
                    )
                    if (!wallCompact) SetupCard(config, onSettings)
                }

                // Cada zona lleva sus propios botones. Si hay pendientes en varias zonas, o la pared
                // está plegada, aquí van los de todo a la vez.
                val zonesWithPending = wallZones(config).count { z -> z.frames.any { Wall.pending.containsKey(it.id) } }
                if (Wall.pending.isNotEmpty() && !searching && (zonesWithPending > 1 || wallCompact)) {
                    Row(
                        Modifier.padding(horizontal = 12.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(enabled = !Wall.busy, onClick = sendAll) { Text("Enviar todo (${Wall.pending.size})") }
                        TextButton(onClick = {
                            sceneFrames = null
                            sceneFromShown = false
                            askSceneName = true
                        }) { Text("Escena con todo") }
                        TextButton(enabled = !Wall.busy, onClick = { Wall.pending = emptyMap() }) { Text("Limpiar todo") }
                    }
                }
                if (Wall.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                if ((Wall.status.isNotBlank() && !searching) || Wall.busy) {
                    Row(
                        Modifier.padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            Wall.status,
                            modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (Wall.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                        if (Wall.busy) {
                            TextButton(onClick = {
                                Wall.status = "Cancelando…"
                                Wall.job?.cancel()
                            }) { Text("Cancelar") }
                        }
                    }
                }

                // La bandeja: de aquí se arrastra a los cuadros.
                Row(
                    Modifier
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .horizontalScroll(rememberScrollState())
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val names = listOf(
                        if (Wall.results.isEmpty()) "Resultados" else "Resultados (${Wall.results.size})",
                        "Biblioteca",
                        "Escenas",
                        "En cuadros",
                    )
                    names.forEachIndexed { i, name ->
                        val chosen = Wall.segment == i
                        Text(
                            name,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .clickable {
                                    Wall.segment = i
                                    if (i == 1) gallery = Gallery.list(ctx)
                                    if (i == 2) scenes = Scenes.list(ctx)
                                }
                                .padding(horizontal = 13.dp, vertical = 8.dp),
                            color = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(trayScroll)) {
                    // Qué imágenes de la bandeja están ya puestas en algún cuadro.
                    val used = HashMap<String, String>()
                    for (f in config.frames) {
                        val p = Wall.pending[f.id]
                        if (p != null) {
                            val before = used[p.item.id]
                            val name = shortName(config, f)
                            used[p.item.id] = if (before == null) name else "$before, $name"
                        }
                    }
                    val onDragStart: (TrayItem, Offset) -> Unit = { item, pos ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        dragItem = item
                        dragPos = pos
                    }
                    val onDrag: (Offset) -> Unit = { delta -> dragPos = dragPos + delta }
                    val onDragEnd: () -> Unit = {
                        val item = dragItem
                        val hit = config.frames.firstOrNull { frameBounds[it.id]?.contains(dragPos) == true }
                        dragItem = null
                        if (item != null && hit != null) assign(item, hit)
                    }
                    val onOpen: (TrayItem) -> Unit = { openItem = it }
                    when (Wall.segment) {
                        0 -> Column {
                            val reference = ImageFacts.reference(config)
                            if (Wall.results.isNotEmpty()) {
                                FilterRow(Wall.results, reference, qualityFilter, { qualityFilter = it }, null, {}, false)
                            }
                            TrayGrid(
                                filtered(Wall.results, reference, qualityFilter, null),
                                if (Wall.results.isNotEmpty()) {
                                    "Ninguna con esa resolución. Toca el filtro otra vez para quitarlo."
                                } else {
                                    "Pide algo abajo, por voz o escrito: «un póster de Star Wars en el cuadro izquierda», «genera un bosque nevado para cada cuadro»."
                                },
                                used, emptySet(), onOpen, onDragStart, onDrag, onDragEnd, reference,
                            )
                        }
                        1 -> Column {
                            Row(
                                Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedTextField(
                                    libQuery, { libQuery = it },
                                    placeholder = { Text("Buscar en la biblioteca") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(28.dp),
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = {
                                    selecting = !selecting
                                    selected = emptySet()
                                }) { Text(if (selecting) "Hecho" else "Seleccionar") }
                            }
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                val megabytes = gallery.sumOf { it.file.length() } / (1024L * 1024L)
                                Text(
                                    "${gallery.size} imágenes · $megabytes MB",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                if (!selecting) {
                                    TextButton(onClick = {
                                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }) { Text("Añadir fotos") }
                                }
                                if (selecting && selected.isNotEmpty()) {
                                    TextButton(onClick = { rotationPaths = selected.toList() }) {
                                        Text("Rotación (${selected.size})")
                                    }
                                }
                                if (selecting && selected.isNotEmpty()) {
                                    TextButton(onClick = {
                                        val paths = selected
                                        confirm = Pair("¿Borrar ${paths.size} imágenes de la biblioteca?") {
                                            for (path in paths) Gallery.delete(ctx, File(path))
                                            gallery = Gallery.list(ctx)
                                            selected = emptySet()
                                            selecting = false
                                        }
                                    }) { Text("Borrar (${selected.size})") }
                                }
                            }
                            val reference = ImageFacts.reference(config)
                            val everything = remember(gallery) {
                                gallery.map { g ->
                                    TrayItem(id = g.file.path, thumb = Ink.shown(g.file), full = g.file, candidate = null, label = g.label)
                                }
                            }
                            val matching = everything.filter { libQuery.isBlank() || it.label.contains(libQuery.trim(), ignoreCase = true) }
                            if (everything.isNotEmpty()) {
                                FilterRow(matching, reference, qualityFilter, { qualityFilter = it }, modeFilter, { modeFilter = it }, true)
                            }
                            val shown = filtered(matching, reference, qualityFilter, modeFilter).take(120)
                            val onLibraryTap: (TrayItem) -> Unit = { item ->
                                if (selecting) {
                                    selected = if (selected.contains(item.id)) selected - item.id else selected + item.id
                                } else {
                                    // Se cierra el teclado de la búsqueda para que la pared vuelva a verse.
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                    openItem = item
                                }
                            }
                            TrayGrid(
                                shown,
                                when {
                                    everything.isEmpty() -> "Aquí quedan las imágenes generadas y las que envíes a un cuadro."
                                    qualityFilter != null || modeFilter != null -> "Nada con esos filtros. Toca un filtro elegido para quitarlo."
                                    else -> "Nada coincide con esa búsqueda."
                                },
                                used, selected, onLibraryTap, onDragStart, onDrag, onDragEnd, reference,
                            )
                        }
                        2 -> SceneList(
                            scenes = scenes,
                            schedules = schedules,
                            busy = Wall.busy,
                            caption = { scene ->
                                @Suppress("UNUSED_VARIABLE")
                                val seen = ImageFacts.version
                                val mode = ImageFacts.sceneMode(scene.entries.map { it.file })
                                listOf(config.scopeLabel(scene.roomId, scene.groupId), if (mode != null) ImageFacts.modeShort(mode) else "")
                                    .filter { it.isNotBlank() }.joinToString(" · ")
                            },
                            onApply = applyScene,
                            onSchedule = { scene -> scheduleScene = scene },
                            onLoad = { scene ->
                                val loaded = Assistant.scenePendings(config, scene)
                                Wall.pending = Wall.pending + loaded.map { Pair(it.first.id, it.second) }
                                Wall.status = "Escena «${scene.name}» cargada en la pared. Pulsa Enviar."
                                // Para verla hay que tener la pared en grande.
                                wallCompact = false
                            },
                            onRename = { scene -> renaming = scene },
                            onCreate = { creatingScene = true },
                            onDelete = { scene ->
                                confirm = Pair("¿Borrar la escena «${scene.name}»?") {
                                    Scenes.delete(ctx, scene.id)
                                    schedules = Schedules.remove(ctx, scene.id)
                                    scenes = Scenes.list(ctx)
                                }
                            },
                        )
                        else -> Column {
                            Row(
                                Modifier.padding(start = 16.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Lo que tienen guardado los cuadros, puesto desde la app de BLOOMIN8. Se queda aquí; «Buscar nuevas» trae solo lo que falte.",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                TextButton(enabled = !Wall.busy, onClick = {
                                    launchTask {
                                        val loaded = Assistant.loadFromFrames(ctx) { Wall.status = it }
                                        Wall.deviceItems = loaded.items
                                        Wall.status = if (loaded.missing.isEmpty()) {
                                            "${loaded.items.size} imágenes de los cuadros, al día. El detalle de cada cuadro está en ⚙ → Log."
                                        } else {
                                            "${loaded.items.size} imágenes leídas. No respondieron: ${loaded.missing.joinToString(", ")}. Mira ⚙ → Log para el detalle."
                                        }
                                        reload()
                                    }
                                }) { Text(if (Wall.deviceItems.isEmpty()) "Cargar" else "Buscar nuevas") }
                            }
                            TrayGrid(
                                Wall.deviceItems,
                                "Pulsa «Cargar»: se despiertan los cuadros y se traen sus imágenes para reutilizarlas en cualquiera de ellos.",
                                used, emptySet(), onOpen, onDragStart, onDrag, onDragEnd, ImageFacts.reference(config),
                            )
                        }
                    }
                }
            }
        }

        // Imagen que sigue al dedo mientras se arrastra.
        val dragged = dragItem
        if (dragged != null) {
            val source = dragged.thumb ?: dragged.full
            val ghost = remember(dragged.id) {
                if (source != null) Renderer.preview(source, 300)?.asImageBitmap() else null
            }
            if (ghost != null) {
                Image(
                    bitmap = ghost,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (dragPos.x - 45.dp.toPx()).roundToInt(),
                                (dragPos.y - 64.dp.toPx()).roundToInt(),
                            )
                        }
                        .size(90.dp, 128.dp)
                        .alpha(0.85f),
                )
            }
        }
    }

    // ---- Diálogos

    val opened = openItem ?: Wall.incoming
    if (opened != null) {
        val openedFile = opened.full
        val pair = Assistant.splitPair(config, emptyList())
        ItemDialog(
            item = opened,
            frames = config.ordered(),
            prepared = openedFile != null && Ink.marked(openedFile),
            onPrepare = {
                closeItem()
                // De partida, el primer cuadro del díptico (o tríptico) que aún no tenga nada pendiente:
                // así, al preparar la segunda obra, ya sale elegido el cuadro que falta.
                val together = config.groups.firstOrNull { it.joint }?.let { config.framesOf(it) } ?: emptyList()
                val first = together.firstOrNull { !Wall.pending.containsKey(it.id) }
                    ?: together.firstOrNull()
                    ?: config.ordered().firstOrNull()
                if (first != null) {
                    launchTask {
                        Wall.status = "Abriendo la imagen para prepararla…"
                        val file = Assistant.ensureFull(ctx, opened, first)
                        if (file == null) {
                            Wall.error = true
                            Wall.status = Assistant.downloadFailure()
                        } else {
                            Wall.status = ""
                            prep = PrepTarget(opened.copy(full = file), file, first)
                        }
                    }
                }
            },
            splitLabel = if (pair != null) "${pair.first.name.ifBlank { "cuadro" }} y ${pair.second.name.ifBlank { "cuadro" }}" else null,
            onSplit = { withGap ->
                closeItem()
                if (pair != null) {
                    launchTask {
                        Wall.status = "Preparando la imagen para repartirla…"
                        val file = Assistant.ensureFull(ctx, opened, pair.first)
                        val parts = if (file != null) Assistant.splitPendings(config, opened, file, pair.first, pair.second, withGap) else null
                        if (file == null) {
                            Wall.error = true
                            Wall.status = Assistant.downloadFailure()
                        } else if (parts == null) {
                            Wall.error = true
                            Wall.status = "Esa imagen no es lo bastante apaisada para repartirla entre dos cuadros."
                        } else {
                            Wall.pending = Wall.pending + parts
                            Wall.status = "Repartida entre ${pair.first.name} y ${pair.second.name}. Toca uno de los dos → Encuadrar para mover o ampliar la ventana conjunta, y pulsa Enviar."
                        }
                    }
                }
            },
            canDelete = openedFile != null && Gallery.contains(ctx, openedFile),
            onAssign = { frame ->
                closeItem()
                assign(opened, frame)
            },
            onDelete = {
                if (openedFile != null) Gallery.delete(ctx, openedFile)
                gallery = Gallery.list(ctx)
                closeItem()
            },
            onClose = closeItem,
        )
    }

    val preparing = prep
    if (preparing != null) {
        PrepDialog(
            ctx = ctx,
            config = config,
            item = preparing.item,
            file = preparing.file,
            initialFrame = preparing.frame,
            onDone = { frame, made, spec ->
                prep = null
                val file = made.full
                if (file != null) {
                    Wall.pending = Wall.pending + Pair(frame.id, Assistant.pendingOf(made, file))
                    Wall.error = false
                    Wall.status = if (spec.isColor) {
                        "Preparada en Color fiel y pendiente en ${frame.name}. Pulsa Enviar."
                    } else {
                        "Preparada para tinta y pendiente en ${frame.name}: se enviará tal cual. Pulsa Enviar."
                    }
                }
                // La paleta elegida queda como la del grupo: de ella parte la obra del cuadro de al lado.
                val group = config.groupOf(frame.id)
                if (group != null && group.mode != spec.mode) {
                    Store.update(ctx) { Layout.setGroup(it, group.id) { g -> g.copy(mode = spec.mode) } }
                }
                gallery = Gallery.list(ctx)
                reload()
            },
            onClose = { prep = null },
        )
    }

    val toRotate = rotationPaths
    if (toRotate != null) {
        RotationDialog(
            count = toRotate.size,
            frames = config.frames,
            look = Looks.current,
            hasAi = config.geminiKey.isNotBlank(),
            onCreate = { frameIds, hours, ai ->
                rotationPaths = null
                selecting = false
                selected = emptySet()
                launchTask {
                    val files = toRotate.map { File(it) }.filter { it.exists() }
                    Wall.status = Assistant.createRotation(ctx, files, frameIds, hours, ai) { Wall.status = it }
                    reload()
                }
            },
            onClose = { rotationPaths = null },
        )
    }

    val asking = confirm
    if (asking != null) {
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(asking.first) },
            confirmButton = {
                TextButton(onClick = {
                    asking.second()
                    confirm = null
                }) { Text("Borrar") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
        )
    }

    val sheetFrame = config.frames.firstOrNull { it.id == sheetFrameId }
    if (sheetFrame != null) {
        FrameSheet(
            ctx = ctx,
            frame = sheetFrame,
            pending = Wall.pending[sheetFrame.id],
            alternatives = Wall.results,
            busy = Wall.busy,
            onUse = { item -> assign(item, sheetFrame) },
            onAdjust = {
                adjustFrameId = sheetFrame.id
                sheetFrameId = null
            },
            onRemove = { Wall.pending = Wall.pending - sheetFrame.id },
            onPrepare = {
                val current = Wall.pending[sheetFrame.id]
                if (current != null) {
                    sheetFrameId = null
                    prep = PrepTarget(current.item, current.file, sheetFrame)
                }
            },
            onSendNow = {
                sheetFrameId = null
                sendOne(sheetFrame)
            },
            onProbe = {
                launchTask {
                    Wall.status = "Despertando y comprobando ${sheetFrame.name}… (si duerme, hasta minuto y medio)"
                    Wall.status = Pusher.probe(ctx, sheetFrame)
                    reload()
                }
            },
            onClose = { sheetFrameId = null },
        )
    }

    val toSchedule = scheduleScene
    if (toSchedule != null) {
        ScheduleDialog(
            scene = toSchedule,
            existing = schedules.firstOrNull { it.sceneId == toSchedule.id },
            lastCheck = Schedules.lastChecked(ctx),
            onSave = { hour, minute, days ->
                schedules = Schedules.set(ctx, Schedule(toSchedule.id, hour, minute, days))
                scheduleScene = null
            },
            onRemove = {
                schedules = Schedules.remove(ctx, toSchedule.id)
                scheduleScene = null
            },
            onClose = { scheduleScene = null },
        )
    }

    val adjustId = adjustFrameId
    val adjustFrame = config.frames.firstOrNull { it.id == adjustId }
    val adjustPending = if (adjustId != null) Wall.pending[adjustId] else null
    // Si la imagen está repartida entre dos cuadros, el encuadre se ajusta en conjunto.
    val splitInfo = adjustPending?.split
    val splitLeft = if (splitInfo != null) config.frames.firstOrNull { it.id == splitInfo.leftId } else null
    val splitRight = if (splitInfo != null) config.frames.firstOrNull { it.id == splitInfo.rightId } else null
    val pendingLeft = if (splitLeft != null) Wall.pending[splitLeft.id] else null
    val pendingRight = if (splitRight != null) Wall.pending[splitRight.id] else null
    if (splitLeft != null && splitRight != null && pendingLeft != null && pendingRight != null &&
        pendingLeft.split != null && pendingLeft.split == pendingRight.split
    ) {
        SplitAdjustDialog(
            left = splitLeft,
            right = splitRight,
            pendingLeft = pendingLeft,
            pendingRight = pendingRight,
            defaultGap = Assistant.gapFraction(config, splitLeft),
            onChange = { a, b ->
                Wall.pending = Wall.pending + Pair(splitLeft.id, a) + Pair(splitRight.id, b)
                if (a.look != Looks.current) Looks.save(ctx, a.look)
            },
            onClose = { adjustFrameId = null },
        )
    } else if (adjustFrame != null && adjustPending != null) {
        AdjustDialog(
            frame = adjustFrame,
            pending = adjustPending,
            onChange = { changed ->
                Wall.pending = Wall.pending + Pair(adjustFrame.id, changed)
                // El último ajuste usado pasa a ser el punto de partida de la siguiente imagen.
                if (changed.look != Looks.current) Looks.save(ctx, changed.look)
            },
            onRemove = { Wall.pending = Wall.pending - adjustFrame.id },
            onUpscale = {
                launchTask {
                    val current = Wall.pending[adjustFrame.id]
                    if (current != null) {
                        Wall.status = "Mejorando la resolución con IA… (hasta 2 min)"
                        val better = Assistant.upscale(ctx, current)
                        Wall.pending = Wall.pending + Pair(adjustFrame.id, better)
                        Wall.status = "Resolución mejorada. Revisa que no haya cambiado detalles."
                    }
                }
            },
            onClose = { adjustFrameId = null },
        )
    }

    val toRename = renaming
    if (toRename != null) {
        var name by remember(toRename.id) { mutableStateOf(toRename.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Cambiar el nombre") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Nombre de la escena") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && name.trim() != toRename.name, onClick = {
                    Scenes.rename(ctx, toRename.id, name.trim())
                    scenes = Scenes.list(ctx)
                    Wall.status = "Escena «${toRename.name}» ahora se llama «${name.trim()}»."
                    renaming = null
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancelar") } },
        )
    }

    if (creatingScene) {
        // Crear una escena: con qué cuadros (por zonas) y con qué imágenes (lo que muestran o lo pendiente).
        val zones = wallZones(config)
        var picked by remember { mutableStateOf(config.frames.map { it.id }.toSet()) }
        var fromPending by remember { mutableStateOf(false) }
        val pendingHere = picked.count { Wall.pending.containsKey(it) }
        AlertDialog(
            onDismissRequest = { creatingScene = false },
            title = { Text("Crear escena") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Con qué cuadros", style = MaterialTheme.typography.labelLarge)
                    for (zone in zones) {
                        val ids = zone.frames.map { it.id }.toSet()
                        val all = picked.containsAll(ids)
                        Row(
                            Modifier.fillMaxWidth().clickable { picked = if (all) picked - ids else picked + ids },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = all, onCheckedChange = { on -> picked = if (on) picked + ids else picked - ids })
                            Text(zone.caption.ifBlank { "Todos los cuadros" }, style = MaterialTheme.typography.titleSmall)
                        }
                        for (f in zone.frames) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 24.dp).clickable {
                                    picked = if (picked.contains(f.id)) picked - f.id else picked + f.id
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = picked.contains(f.id),
                                    onCheckedChange = { on -> picked = if (on) picked + f.id else picked - f.id },
                                )
                                Text(f.name)
                            }
                        }
                    }
                    Text("Con qué imágenes", style = MaterialTheme.typography.labelLarge)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = !fromPending, onClick = { fromPending = false })
                        Text("Lo que muestran ahora")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = fromPending, enabled = pendingHere > 0, onClick = { fromPending = true })
                        Text(if (pendingHere > 0) "Lo pendiente en la pared ($pendingHere)" else "Lo pendiente en la pared (no hay)")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = picked.isNotEmpty(), onClick = {
                    sceneFrames = picked
                    sceneFromShown = !fromPending
                    creatingScene = false
                    askSceneName = true
                }) { Text("Siguiente") }
            },
            dismissButton = { TextButton(onClick = { creatingScene = false }) { Text("Cancelar") } },
        )
    }

    if (askSceneName) {
        var name by remember { mutableStateOf("") }
        val only = sceneFrames
        val fromShown = sceneFromShown
        // Cada imagen de la escena, con su encuadre: lo pendiente, o lo que muestran ya (que está a su medida).
        val chosen: Map<String, Pending> = if (fromShown) {
            val shown = remember(only) { Assistant.shownNow(ctx, only ?: config.frames.map { it.id }) }
            shown.mapValues { (frameId, file) ->
                val frame = config.frames.first { it.id == frameId }
                Pending(TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = frame.name), file, 0.5f, 0.5f, 1f)
            }
        } else if (only == null) {
            Wall.pending
        } else {
            Wall.pending.filterKeys { only.contains(it) }
        }
        val absent = if (fromShown) config.ordered().filter { (only == null || only.contains(it.id)) && !chosen.containsKey(it.id) } else emptyList()
        // Una escena cuyos cuadros son todos de una habitación (o de un grupo) queda ligada a ella.
        val reach = config.scopeOf(chosen.keys)
        val reachLabel = config.scopeLabel(reach.first, reach.second)
        AlertDialog(
            onDismissRequest = { askSceneName = false },
            title = { Text("Guardar escena") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nombre (p. ej. Navidad)") }, singleLine = true)
                    if (fromShown) {
                        Text(
                            "Con lo que muestran ahora ${chosen.size} cuadro(s), según lo último que vio la app. " +
                                "Si lo cambiaste desde la app de BLOOMIN8, usa antes «Ver qué muestran ahora» en el menú ⋮." +
                                if (absent.isNotEmpty()) " Sin imagen conocida: ${absent.joinToString(", ") { it.name }}." else "",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (reachLabel.isNotBlank()) {
                        Text(
                            "Escena de $reachLabel: cada imagen irá al cuadro que ocupe su puesto, de izquierda a derecha.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && chosen.isNotEmpty(), onClick = {
                    val places = config.framesOfScope(reach.first, reach.second).map { it.id }
                    val entries = chosen.map {
                        SceneEntry(it.key, it.value.file, it.value.cx, it.value.cy, it.value.zoom, places.indexOf(it.key))
                    }
                    Scenes.save(ctx, name.trim(), entries, reach.first, reach.second)
                    scenes = Scenes.list(ctx)
                    Wall.status = "Escena «${name.trim()}» guardada."
                    askSceneName = false
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { askSceneName = false }) { Text("Cancelar") } },
        )
    }
}

// ---------------------------------------------------------------- Piezas

/** Dibuja la parte de la imagen que se verá en el cuadro con el encuadre dado. */
@Composable
fun CropCanvas(bitmap: ImageBitmap, cx: Float, cy: Float, zoom: Float, modifier: Modifier, look: Look? = null) {
    val filter = if (look != null) ColorFilter.colorMatrix(ColorMatrix(look.matrix())) else null
    Canvas(modifier) {
        if (size.width > 1f && size.height > 1f) {
            val r = Renderer.cropRect(bitmap.width, bitmap.height, size.width / size.height, cx, cy, zoom)
            val left = r.left.roundToInt().coerceIn(0, bitmap.width - 1)
            val top = r.top.roundToInt().coerceIn(0, bitmap.height - 1)
            val w = min(max(1, r.width().roundToInt()), bitmap.width - left)
            val h = min(max(1, r.height().roundToInt()), bitmap.height - top)
            drawImage(
                image = bitmap,
                srcOffset = IntOffset(left, top),
                srcSize = IntSize(w, h),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                colorFilter = filter,
            )
        }
    }
}

/** Deslizadores de saturación, contraste y brillo. */
@Composable
fun LookSliders(look: Look, onChange: (Look) -> Unit) {
    val percent: (Float) -> String = { v ->
        val p = (v * 100f).roundToInt()
        if (p > 0) "+$p %" else "$p %"
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Saturación ${percent(look.saturation - 1f)}", modifier = Modifier.width(140.dp), style = MaterialTheme.typography.labelMedium)
            Slider(look.saturation, { onChange(look.copy(saturation = it)) }, valueRange = 0f..2f, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Contraste ${percent(look.contrast - 1f)}", modifier = Modifier.width(140.dp), style = MaterialTheme.typography.labelMedium)
            Slider(look.contrast, { onChange(look.copy(contrast = it)) }, valueRange = 0.5f..1.5f, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Brillo ${percent(look.brightness)}", modifier = Modifier.width(140.dp), style = MaterialTheme.typography.labelMedium)
            Slider(look.brightness, { onChange(look.copy(brightness = it)) }, valueRange = -0.3f..0.3f, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
fun FrameTile(
    ctx: Context,
    frame: Frame,
    tileHeight: Dp,
    pending: Pending?,
    highlighted: Boolean,
    active: Boolean,
    tick: Int,
    onBounds: (Rect) -> Unit,
    onTap: () -> Unit,
    compact: Boolean = false,
) {
    val aspect = frame.targetWidth / frame.targetHeight.toFloat()
    val borderColor = when {
        highlighted || active -> MaterialTheme.colorScheme.primary
        pending != null -> MaterialTheme.colorScheme.tertiary
        else -> Color(0xFF4A4037)
    }
    val borderWidth = if (highlighted || active) 4.dp else if (pending != null) 3.dp else 1.dp
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .height(tileHeight)
                .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                .shadow(if (compact) 2.dp else 10.dp, RoundedCornerShape(3.dp))
                .background(Color(0xFF2B241E))
                .border(if (compact) minOf(borderWidth, 2.dp) else borderWidth, borderColor, RoundedCornerShape(3.dp))
                .padding(if (compact) 2.dp else 5.dp)
                .background(Color.White)
                .onGloballyPositioned { onBounds(it.boundsInRoot()) }
                .semantics {
                    contentDescription = "Cuadro ${frame.name}" + if (pending != null) ", con imagen pendiente de enviar" else ""
                }
                .clickable { onTap() },
        ) {
            if (pending != null) {
                val bitmap = remember(pending.file.path) { Renderer.preview(Ink.shown(pending.file), 700)?.asImageBitmap() }
                if (bitmap != null) CropCanvas(bitmap, pending.cx, pending.cy, pending.zoom, Modifier.fillMaxSize(), pending.look)
            } else {
                val thumb = Pusher.thumbFile(ctx, frame.id)
                val bitmap = remember(frame.id, thumb.lastModified(), tick) {
                    if (thumb.exists()) Renderer.preview(thumb, 500)?.asImageBitmap() else null
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        if (compact) return@Column
        Text(
            frame.name.ifBlank { "Cuadro" },
            modifier = Modifier.padding(top = 8.dp).width(maxOf(tileHeight * aspect, 76.dp)),
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
        val noBle = frame.bleMac.isBlank()
        val lowBattery = frame.battery in 0..20
        val sub = when {
            active -> "enviando…"
            pending != null -> "pendiente"
            noBle -> "sin Bluetooth"
            lowBattery -> "batería baja ${frame.battery}%"
            frame.battery >= 0 -> "${frame.battery}%"
            else -> ""
        }
        if (sub.isNotBlank()) {
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = if ((noBle || lowBattery) && pending == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun TrayGrid(
    list: List<TrayItem>,
    emptyText: String,
    used: Map<String, String>,
    selected: Set<String>,
    onTap: (TrayItem) -> Unit,
    onDragStart: (TrayItem, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    reference: Pair<Int, Int> = Pair(2160, 3060),
) {
    val ctx = LocalContext.current
    LaunchedEffect(list) { ImageFacts.learn(ctx, list) }
    if (list.isEmpty()) {
        Text(emptyText, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    } else {
        Column {
            Text(
                "Mantén pulsada una imagen para arrastrarla a un cuadro; tócala para ver opciones.",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.labelSmall,
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(list, key = { it.id }) { item ->
                    TrayThumb(item, used[item.id], selected.contains(item.id), onTap, onDragStart, onDrag, onDragEnd, reference)
                }
            }
        }
    }
}

@Composable
fun TrayThumb(
    item: TrayItem,
    usedBy: String?,
    selected: Boolean,
    onTap: (TrayItem) -> Unit,
    onDragStart: (TrayItem, Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    reference: Pair<Int, Int> = Pair(2160, 3060),
) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val source = item.thumb ?: item.full
    val bitmap = remember(item.id) { if (source != null) Renderer.preview(source, 360)?.asImageBitmap() else null }
    Box(
        Modifier
            .aspectRatio(0.706f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(
                if (selected) 4.dp else 0.dp,
                if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(12.dp),
            )
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(item.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset -> onDragStart(item, origin + offset) },
                    onDrag = { change, amount ->
                        change.consume()
                        onDrag(amount)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                )
            }
            .clickable { onTap(item) },
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = item.label.ifBlank { "Imagen" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(if (item.ok) 1f else 0.45f),
            )
        }
        // Resolución, con un punto de color: verde si llena el cuadro, ámbar si hay que ampliarla algo, rojo si poco.
        // Lo ya averiguado de la imagen (se calcula una vez, en segundo plano, y se guarda).
        @Suppress("UNUSED_VARIABLE")
        val seen = ImageFacts.version
        val size = ImageFacts.size(item)
        val quality = ImageFacts.quality(size, reference)
        if (size != null) {
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .semantics { contentDescription = "Resolución ${quality?.label ?: ""}".trim() }
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (quality != null) Box(Modifier.size(8.dp).clip(CircleShape).background(quality.color))
                Text("${size.first}×${size.second}", color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        // Modo especial en que está preparada, si lo está.
        val mode = ImageFacts.mode(item)
        if (mode != null) {
            Text(
                ImageFacts.modeShort(mode),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(start = 6.dp, end = 6.dp, bottom = 26.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
        if (usedBy != null) {
            Text(
                "✓ $usedBy",
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.tertiary)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.onTertiary,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun SceneList(
    scenes: List<Scene>,
    schedules: List<Schedule>,
    busy: Boolean,
    caption: (Scene) -> String,
    onApply: (Scene) -> Unit,
    onLoad: (Scene) -> Unit,
    onSchedule: (Scene) -> Unit,
    onDelete: (Scene) -> Unit,
    onRename: (Scene) -> Unit = {},
    onCreate: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (scenes.isEmpty()) {
                    "Una escena guarda qué imagen va en cada cuadro. Luego la pones aquí o por voz: «pon la escena Navidad»."
                } else {
                    "${scenes.size} escena(s). Por voz: «pon la escena ${scenes.first().name}»."
                },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onCreate) { Text("Crear escena") }
        }
        for (scene in scenes) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 6.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (entry in scene.entries.take(4)) {
                            val bitmap = remember(entry.file.path) { Renderer.preview(Ink.shown(entry.file), 200)?.asImageBitmap() }
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(46.dp).height(65.dp).clip(RoundedCornerShape(6.dp)),
                                )
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 6.dp)) {
                            Text(scene.name, style = MaterialTheme.typography.titleMedium)
                            val schedule = schedules.firstOrNull { it.sceneId == scene.id }
                            // Si es de una habitación o de un grupo, se dice: se aplica por posición.
                            val where = caption(scene)
                            val place = if (where.isBlank()) "" else "$where · "
                            Text(
                                place + if (schedule != null) "Programada · ${schedule.label}" else "${scene.entries.size} cuadro(s) · sin programar",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = !busy, onClick = { onApply(scene) }) { Text("Aplicar") }
                        TextButton(onClick = { onLoad(scene) }) { Text("Ver en pared") }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { onRename(scene) }) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Cambiar el nombre de la escena")
                        }
                        IconButton(onClick = { onSchedule(scene) }) {
                            Icon(Icons.Outlined.Schedule, contentDescription = "Programar la escena")
                        }
                        IconButton(onClick = { onDelete(scene) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Borrar la escena")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ItemDialog(
    item: TrayItem,
    frames: List<Frame>,
    prepared: Boolean,
    onPrepare: () -> Unit,
    splitLabel: String?,
    onSplit: (Boolean) -> Unit,
    canDelete: Boolean,
    onAssign: (Frame) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    val source = item.thumb ?: item.full
    val bitmap = remember(item.id) { if (source != null) Renderer.preview(source, 900)?.asImageBitmap() else null }
    AlertDialog(
        onDismissRequest = onClose,
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier.fillMaxWidth().height(300.dp),
                    )
                }
                if (item.label.isNotBlank()) Text(item.label, style = MaterialTheme.typography.bodySmall)
                if (prepared) {
                    Text(
                        "Preparada para tinta: al cuadro de su tamaño se le envía tal cual, sin retoques.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                for (frame in frames) {
                    OutlinedButton(onClick = { onAssign(frame) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Poner en ${frame.name.ifBlank { "cuadro" }}")
                    }
                }
                if (!prepared && frames.isNotEmpty()) SpecialModesButton(enabled = true, onClick = onPrepare)
                if (splitLabel != null) {
                    Text(
                        "Repartir entre $splitLabel (para imágenes apaisadas)",
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    OutlinedButton(onClick = { onSplit(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Como una ventana (respeta el hueco)")
                    }
                    OutlinedButton(onClick = { onSplit(false) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Dos mitades seguidas")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
        dismissButton = {
            if (canDelete) TextButton(onClick = onDelete) { Text("Borrar de la biblioteca") }
        },
    )
}

@Composable
fun AdjustDialog(
    frame: Frame,
    pending: Pending,
    onChange: (Pending) -> Unit,
    onRemove: () -> Unit,
    onUpscale: () -> Unit,
    onClose: () -> Unit,
) {
    val prepared = remember(pending.file.path) { Ink.marked(pending.file) }
    val bitmap = remember(pending.file.path) { Renderer.preview(Ink.shown(pending.file), 1400)?.asImageBitmap() }
    val dims = remember(pending.file.path) { Renderer.bounds(pending.file) }
    var cx by remember { mutableFloatStateOf(pending.cx) }
    var cy by remember { mutableFloatStateOf(pending.cy) }
    var zoom by remember { mutableFloatStateOf(pending.zoom) }
    var look by remember { mutableStateOf(pending.look) }
    val aspect = frame.targetWidth / frame.targetHeight.toFloat()
    val done: () -> Unit = {
        onChange(pending.copy(cx = cx, cy = cy, zoom = zoom, look = look))
        onClose()
    }

    Dialog(onDismissRequest = done, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Encuadre para ${frame.name.ifBlank { "el cuadro" }}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Arrastra para mover y pellizca para ampliar. Lo que ves es lo que saldrá.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (prepared) {
                    val exact = dims != null && dims.first == frame.targetWidth && dims.second == frame.targetHeight
                    Text(
                        if (exact) {
                            "Imagen preparada para tinta: se envía tal cual. Si la amplías o la mueves, se recompone y puede perder la tinta pura."
                        } else {
                            "Imagen preparada para tinta, pero para otro tamaño de panel: aquí se reescalará. Mejor prepárala de nuevo para este cuadro."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else if (dims != null) {
                    val short = dims.first < frame.targetWidth * 0.8f || dims.second < frame.targetHeight * 0.8f
                    val advice = if (short) " Se queda corta: «Mejorar con IA» la redibuja a más resolución (tiene coste)." else ""
                    Text(
                        "Imagen de ${dims.first}x${dims.second}; el cuadro es de ${frame.targetWidth}x${frame.targetHeight}.$advice",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (Wall.busy && Wall.status.isNotBlank()) Text(Wall.status, style = MaterialTheme.typography.bodySmall)
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val fitWidth = minOf(maxWidth, maxHeight * aspect)
                    if (bitmap != null) {
                        CropCanvas(
                            bitmap, cx, cy, zoom,
                            Modifier
                                .width(fitWidth)
                                .height(fitWidth / aspect)
                                .border(1.dp, MaterialTheme.colorScheme.outline)
                                .testTag("encuadre")
                                .pointerInput(Unit) {
                                    detectTransformGestures { _, pan, zoomChange, _ ->
                                        val z = (zoom * zoomChange).coerceIn(1f, 5f)
                                        val region = Renderer.regionFraction(bitmap.width, bitmap.height, aspect, z)
                                        val rw = region.first
                                        val rh = region.second
                                        val viewW = max(1, size.width).toFloat()
                                        val viewH = max(1, size.height).toFloat()
                                        cx = (cx - pan.x / viewW * rw).coerceIn(rw / 2f, 1f - rw / 2f)
                                        cy = (cy - pan.y / viewH * rh).coerceIn(rh / 2f, 1f - rh / 2f)
                                        zoom = z
                                    }
                                },
                            look,
                        )
                    } else {
                        Text("No se puede previsualizar esta imagen.")
                    }
                }
                if (!prepared) LookSliders(look) { look = it }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        onRemove()
                        onClose()
                    }) { Text("Quitar") }
                    TextButton(onClick = {
                        cx = pending.item.cx
                        cy = pending.item.cy
                        zoom = 1f
                    }) { Text("Centrar") }
                    if (!prepared) {
                        TextButton(onClick = { look = Look(1f, 1f, 0f) }) { Text("Sin filtro") }
                        TextButton(enabled = !Wall.busy, onClick = {
                            onChange(pending.copy(cx = cx, cy = cy, zoom = zoom, look = look))
                            onUpscale()
                        }) { Text("Mejorar con IA") }
                    }
                }
                Button(onClick = done, modifier = Modifier.fillMaxWidth()) { Text("Listo") }
            }
        }
    }
}

/** Ficha de un cuadro: carrusel de alternativas, anteriores y comprobación. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FrameSheet(
    ctx: Context,
    frame: Frame,
    pending: Pending?,
    alternatives: List<TrayItem>,
    busy: Boolean,
    onUse: (TrayItem) -> Unit,
    onAdjust: () -> Unit,
    onRemove: () -> Unit,
    onPrepare: () -> Unit,
    onSendNow: () -> Unit,
    onProbe: () -> Unit,
    onClose: () -> Unit,
) {
    val currentId = pending?.item?.id
    val list = remember(alternatives, currentId) {
        val base = ArrayList<TrayItem>()
        val current = pending?.item
        if (current != null && alternatives.none { it.id == current.id }) base.add(current)
        base.addAll(alternatives)
        base
    }
    val aspect = frame.targetWidth / frame.targetHeight.toFloat()
    val history = remember(frame.id, Wall.tick) { History.list(ctx, frame.id) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(frame.name.ifBlank { "Cuadro" }, style = MaterialTheme.typography.titleMedium)
                        val battery = if (frame.battery >= 0) "batería ${frame.battery}%" else "batería sin leer"
                        val ble = if (frame.bleMac.isBlank()) "sin Bluetooth configurado" else "Bluetooth configurado"
                        Text(
                            "${frame.targetWidth}x${frame.targetHeight} · $battery · $ble",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = onClose) { Text("Cerrar") }
                }
                if (busy && Wall.status.isNotBlank()) Text(Wall.status, style = MaterialTheme.typography.bodySmall)

                // Lo que más se usa, lo primero: quitar, encuadrar, pasar a tinta y enviar.
                if (pending != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onRemove, modifier = Modifier.weight(1f)) { Text("Quitar", maxLines = 1) }
                        OutlinedButton(onClick = onAdjust, modifier = Modifier.weight(1f)) { Text("Encuadrar", maxLines = 1) }
                    }
                    if (!Ink.marked(pending.file)) SpecialModesButton(enabled = !busy, onClick = onPrepare)
                    Button(enabled = !busy, onClick = onSendNow, modifier = Modifier.fillMaxWidth()) {
                        Text("Enviar ahora a este cuadro")
                    }
                }

                if (list.isNotEmpty()) {
                    val start = max(0, list.indexOfFirst { it.id == currentId })
                    val pagerState = rememberPagerState(initialPage = start, pageCount = { list.size })
                    Text(
                        "Desliza para ver alternativas · ${pagerState.currentPage + 1} de ${list.size}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth().testTag("carrusel")) { page ->
                        val item = list[page]
                        val full = item.full
                        // De una preparada para tinta se enseña su vista reducida: el tramado, encogido, se ve a puntos.
                        val source = if (full != null && full.exists()) Ink.shown(full) else item.thumb
                        val bitmap = remember(item.id, source?.path) {
                            if (source != null) Renderer.preview(source, 1000)?.asImageBitmap() else null
                        }
                        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                                    .background(Color.White)
                                    .border(1.dp, MaterialTheme.colorScheme.outline),
                            ) {
                                if (bitmap != null) CropCanvas(bitmap, item.cx, item.cy, 1f, Modifier.fillMaxSize())
                            }
                            val quality = if (full != null && full.exists()) "" else " · vista previa, cargando la completa…"
                            Text(item.label + quality, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                    }
                    val shown = list[pagerState.currentPage.coerceIn(0, list.size - 1)]
                    val isCurrent = currentId != null && currentId == shown.id
                    FilledTonalButton(enabled = !busy && !isCurrent, onClick = { onUse(shown) }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isCurrent) "Es la elegida para este cuadro" else "Usar esta")
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val thumb = Pusher.thumbFile(ctx, frame.id)
                        val bitmap = remember(frame.id, thumb.lastModified()) {
                            if (thumb.exists()) Renderer.preview(thumb, 1000)?.asImageBitmap() else null
                        }
                        if (bitmap != null) {
                            Image(bitmap = bitmap, contentDescription = null, modifier = Modifier.fillMaxSize())
                        } else {
                            Text("Pide algo en la barra de abajo o arrastra una imagen a este cuadro.")
                        }
                    }
                }

                if (history.isNotEmpty()) {
                    Text("Anteriores en este cuadro (toca para volver a ponerla)", style = MaterialTheme.typography.labelMedium)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (file in history) {
                            val bitmap = remember(file.path) { Renderer.preview(file, 200)?.asImageBitmap() }
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .width(56.dp)
                                        .height(80.dp)
                                        .clickable(enabled = !busy) {
                                            onUse(TrayItem(id = file.path, thumb = file, full = file, candidate = null, label = "Anterior"))
                                        },
                                )
                            }
                        }
                    }
                }
                OutlinedButton(enabled = !busy, onClick = onProbe) { Text("Despertar y comprobar") }
            }
        }
    }
}

@Composable
fun ScheduleDialog(
    scene: Scene,
    existing: Schedule?,
    lastCheck: Long,
    onSave: (Int, Int, String) -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    var time by remember { mutableStateOf(if (existing != null) "%02d:%02d".format(existing.hour, existing.minute) else "08:00") }
    var days by remember { mutableStateOf(existing?.days ?: "all") }
    val parts = time.trim().split(":", ".", "h")
    val hour = parts.getOrNull(0)?.trim()?.toIntOrNull()
    val minute = if (parts.size > 1) parts[1].trim().toIntOrNull() else 0
    val valid = hour != null && minute != null && hour in 0..23 && minute in 0..59

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Programar «${scene.name}»") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(time, { time = it }, label = { Text("Hora (HH:MM)") }, singleLine = true)
                val options = listOf(Pair("all", "Todos los días"), Pair("weekdays", "De lunes a viernes"), Pair("weekend", "Fines de semana"))
                for (option in options) {
                    if (days == option.first) {
                        Button(onClick = {}, modifier = Modifier.fillMaxWidth()) { Text(option.second) }
                    } else {
                        OutlinedButton(onClick = { days = option.first }, modifier = Modifier.fillMaxWidth()) { Text(option.second) }
                    }
                }
                Text(
                    "Se aplica sola con el móvil en casa. Android puede retrasarla hasta media hora o más si el móvil está en reposo.",
                    style = MaterialTheme.typography.bodySmall,
                )
                val checked = if (lastCheck > 0L) {
                    "Última comprobación automática: " + SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(lastCheck))
                } else {
                    "Todavía no ha habido ninguna comprobación automática."
                }
                val ran = if (existing != null && existing.lastRun.isNotBlank()) " Última vez aplicada: ${existing.lastRun}." else ""
                Text(checked + "." + ran, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                if (hour != null && minute != null) onSave(hour, minute, days)
            }) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                if (existing != null) TextButton(onClick = onRemove) { Text("Quitar") }
                TextButton(onClick = onClose) { Text("Cancelar") }
            }
        },
    )
}

/** Lo que falta por configurar, a la vista en la pared hasta que esté resuelto. */
@Composable
fun SetupCard(config: Config, onSettings: () -> Unit) {
    val missing = ArrayList<String>()
    if (config.frames.isEmpty()) missing.add("Dar de alta los cuadros: ⚙ → Cuadros → Detectar cuadros.")
    if (config.geminiKey.isBlank()) missing.add("Clave de Gemini, para entender lo que pides y generar imágenes.")
    if (config.serperKey.isBlank() && config.braveKey.isBlank()) missing.add("Clave de Serper, para buscar imágenes en internet.")
    val noBle = config.frames.filter { it.bleMac.isBlank() }
    if (noBle.isNotEmpty()) {
        missing.add("Sin Bluetooth: ${noBle.joinToString(", ") { it.name.ifBlank { "cuadro" } }}. Se aprende solo la primera vez que se despierta.")
    }
    if (missing.isEmpty()) return
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable { onSettings() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (line in missing) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        Text("Configurar", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** Encuadre conjunto de una imagen repartida entre dos cuadros: se mueve y amplía la ventana entera. */
@Composable
fun SplitAdjustDialog(
    left: Frame,
    right: Frame,
    pendingLeft: Pending,
    pendingRight: Pending,
    defaultGap: Float,
    onChange: (Pending, Pending) -> Unit,
    onClose: () -> Unit,
) {
    val bitmap = remember(pendingLeft.file.path) { Renderer.preview(pendingLeft.file, 1800)?.asImageBitmap() }
    var center by remember { mutableFloatStateOf((pendingLeft.cx + pendingRight.cx) / 2f) }
    var cy by remember { mutableFloatStateOf(pendingLeft.cy) }
    var zoom by remember { mutableFloatStateOf(pendingLeft.zoom) }
    var gap by remember { mutableFloatStateOf(pendingLeft.split?.gap ?: 0f) }
    var look by remember { mutableStateOf(pendingLeft.look) }
    val frameAspect = left.targetWidth / left.targetHeight.toFloat()

    val done: () -> Unit = {
        if (bitmap != null) {
            val g = Assistant.splitCenters(frameAspect, bitmap.width / bitmap.height.toFloat(), gap, center, zoom)
            val info = SplitInfo(left.id, right.id, gap)
            onChange(
                pendingLeft.copy(cx = g[0], cy = cy, zoom = g[2], split = info, look = look),
                pendingRight.copy(cx = g[1], cy = cy, zoom = g[2], split = info, look = look),
            )
        }
        onClose()
    }

    Dialog(onDismissRequest = done, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Encuadre conjunto", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Arrastra para mover la ventana y pellizca para ampliarla; los dos cuadros se mueven juntos. " +
                        "El hueco entre ellos es el de la pared.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (bitmap != null) {
                        val imageAspect = bitmap.width / bitmap.height.toFloat()
                        val g = Assistant.splitCenters(frameAspect, imageAspect, gap, center, zoom)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .testTag("reparto")
                                .pointerInput(Unit) {
                                    detectTransformGestures { _, pan, zoomChange, _ ->
                                        val scaled = Assistant.splitCenters(frameAspect, imageAspect, gap, center, zoom * zoomChange)
                                        val viewW = max(1, size.width).toFloat()
                                        val viewH = max(1, size.height).toFloat()
                                        val moved = Assistant.splitCenters(
                                            frameAspect, imageAspect, gap, center - pan.x / viewW * scaled[5], scaled[2],
                                        )
                                        val rh = Renderer.regionFraction(bitmap.width, bitmap.height, frameAspect, moved[2]).second
                                        center = moved[3]
                                        zoom = moved[2]
                                        cy = (cy - pan.y / viewH * rh).coerceIn(rh / 2f, 1f - rh / 2f)
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CropCanvas(
                                bitmap, g[0], cy, g[2],
                                Modifier.weight(1f).aspectRatio(frameAspect).border(2.dp, MaterialTheme.colorScheme.outline),
                                look,
                            )
                            if (gap > 0.01f) Spacer(Modifier.weight(gap)) else Spacer(Modifier.width(3.dp))
                            CropCanvas(
                                bitmap, g[1], cy, g[2],
                                Modifier.weight(1f).aspectRatio(frameAspect).border(2.dp, MaterialTheme.colorScheme.outline),
                                look,
                            )
                        }
                    } else {
                        Text("No se puede previsualizar esta imagen.")
                    }
                }
                LookSliders(look) { look = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { gap = if (gap > 0.01f) 0f else defaultGap }) {
                        Text(if (gap > 0.01f) "Quitar hueco (mitades seguidas)" else "Respetar el hueco (ventana)")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = done) { Text("Listo") }
                }
            }
        }
    }
}

/** Opciones para convertir un grupo de fotos en una rotación dentro de los cuadros. */
@Composable
fun RotationDialog(
    count: Int,
    frames: List<Frame>,
    look: Look,
    hasAi: Boolean,
    onCreate: (Set<String>, Float, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var chosen by remember { mutableStateOf(frames.map { it.id }.toSet()) }
    var hours by remember { mutableStateOf("1") }
    var ai by remember { mutableStateOf(hasAi) }
    val parsed = hours.trim().replace(',', '.').toFloatOrNull()
    val percent: (Float) -> String = { v ->
        val p = (v * 100f).roundToInt()
        if (p > 0) "+$p %" else "$p %"
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Rotación de $count fotos") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("En qué cuadros", style = MaterialTheme.typography.labelLarge)
                for (frame in frames) {
                    val on = chosen.contains(frame.id)
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = if (on) chosen - frame.id else chosen + frame.id },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = { chosen = if (on) chosen - frame.id else chosen + frame.id })
                        Text(frame.name.ifBlank { "Cuadro" })
                    }
                }
                OutlinedTextField(
                    hours, { hours = it },
                    label = { Text("Cambiar cada (horas)") },
                    singleLine = true,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = ai && hasAi, onCheckedChange = { ai = it }, enabled = hasAi)
                    Text("  Encuadre automático con IA")
                }
                Text(
                    "A cada foto se le aplica tu ajuste actual (saturación ${percent(look.saturation - 1f)}, " +
                        "contraste ${percent(look.contrast - 1f)}, brillo ${percent(look.brightness)}). " +
                        "Con el encuadre con IA, una copia pequeña de cada foto se envía a Gemini para localizar lo importante. " +
                        "La rotación sustituye a la anterior y la ejecuta el propio cuadro.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = chosen.isNotEmpty() && parsed != null && parsed > 0f, onClick = {
                if (parsed != null) onCreate(chosen, parsed, ai && hasAi)
            }) { Text("Crear rotación") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}
