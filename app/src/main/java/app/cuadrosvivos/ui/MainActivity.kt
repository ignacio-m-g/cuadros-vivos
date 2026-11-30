package app.cuadrosvivos.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.cuadrosvivos.ai.Assistant
import app.cuadrosvivos.ai.Gemini
import app.cuadrosvivos.ai.Order
import app.cuadrosvivos.ai.Proposal
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Scene
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Renderer
import app.cuadrosvivos.frame.BleDevice
import app.cuadrosvivos.frame.BleWaker
import app.cuadrosvivos.frame.Discovery
import app.cuadrosvivos.frame.Pusher
import app.cuadrosvivos.update.SelfUpdate
import app.cuadrosvivos.update.UpdateInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Se incrementa cada vez que la app vuelve a primer plano, para volver a buscar actualizaciones. */
val resumeTick = mutableIntStateOf(0)

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                App()
            }
        }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current.applicationContext
    var config by remember { mutableStateOf(Store.load(ctx)) }
    var tab by remember { mutableIntStateOf(0) }

    val change: ((Config) -> Config) -> Unit = { transform ->
        config = Store.update(ctx, transform)
    }
    val reload: () -> Unit = { config = Store.load(ctx) }

    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateStatus by remember { mutableStateOf("") }
    LaunchedEffect(resumeTick.intValue) { update = SelfUpdate.check(ctx) }

    val titles = listOf("Pedir", "Biblioteca", "Escenas", "Cuadros", "Ajustes", "Log")
    Scaffold { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val pending = update
            if (pending != null) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        updateStatus.ifBlank { "Hay una versión nueva (compilación ${pending.build})" },
                        Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        updateStatus = "Descargando…"
                        scope.launch { updateStatus = SelfUpdate.install(ctx, pending) }
                    }) { Text("Actualizar") }
                }
            }
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                titles.forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                }
            }
            when (tab) {
                0 -> AskTab(ctx, scope, reload)
                1 -> LibraryTab(ctx, scope, config, reload)
                2 -> ScenesTab(ctx, scope, reload)
                3 -> FramesTab(ctx, config, change, reload)
                4 -> SettingsTab(config, change)
                else -> LogTab(ctx)
            }
        }
    }
}

// ---------------------------------------------------------------- Pedir

/** Estado de la pestaña Pedir fuera de la composición: sobrevive al cambiar de pestaña. */
object AskState {
    var text by mutableStateOf("")
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var order by mutableStateOf<Order?>(null)
    var proposals by mutableStateOf(listOf<Proposal>())
    var cursor by mutableIntStateOf(0)
}

@Composable
fun AskTab(ctx: Context, scope: CoroutineScope, reload: () -> Unit) {
    var text by AskState::text
    var busy by AskState::busy
    var status by AskState::status
    var order by AskState::order
    var proposals by AskState::proposals
    var cursor by AskState::cursor
    var sceneName by remember { mutableStateOf("") }

    // Interpreta la orden (si es nueva) y prepara propuestas a partir de la posición indicada.
    val prepare: (String, Order?, Int) -> Unit = { spoken, known, from ->
        if (!busy && (spoken.isNotBlank() || known != null)) {
            busy = true
            scope.launch {
                try {
                    val scene = if (known == null) Scenes.match(ctx, spoken) else null
                    if (scene != null) {
                        status = "Aplicando la escena «${scene.name}»…"
                        status = Assistant.send(ctx, sceneProposals(ctx, scene)) { status = it }
                        reload()
                    } else {
                    var current = known
                    if (current == null) {
                        status = "Interpretando la orden…"
                        Assistant.clearCache(ctx)
                        current = Assistant.interpret(ctx, spoken)
                    }
                    order = current
                    val result = Assistant.propose(ctx, current, from) { status = it }
                    proposals = result.proposals
                    cursor = result.cursor
                    status = if (current.mode == "search") "Búsqueda: «${current.query}»" else "Imágenes generadas"
                    }
                } catch (e: Exception) {
                    status = "Error: ${e.message}"
                }
                busy = false
            }
        }
    }

    val speech = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!heard.isNullOrBlank()) {
                text = heard
                proposals = emptyList()
                prepare(heard, null, 0)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            text, { text = it },
            label = { Text("¿Qué pongo en los cuadros?") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
                intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "¿Qué pongo en los cuadros?")
                try {
                    speech.launch(intent)
                } catch (e: Exception) {
                    status = "Este móvil no tiene reconocimiento de voz disponible"
                }
            }) { Text("Hablar") }
            OutlinedButton(enabled = !busy && text.isNotBlank(), onClick = {
                proposals = emptyList()
                prepare(text, null, 0)
            }) { Text("Buscar o crear") }
        }
        if (status.isNotBlank()) Text(status)

        for (p in proposals) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(p.frame.name, style = MaterialTheme.typography.titleMedium)
                    val bitmap = remember(p.file.path) { Renderer.preview(p.file, 900) }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().height(320.dp),
                        )
                    }
                    Text(p.label, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (proposals.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    val toSend = proposals
                    busy = true
                    scope.launch {
                        status = try {
                            Assistant.send(ctx, toSend) { status = it }
                        } catch (e: Exception) {
                            "Error: ${e.message}"
                        }
                        reload()
                        busy = false
                    }
                }) { Text("Enviar") }
                OutlinedButton(enabled = !busy, onClick = { prepare(text, order, cursor) }) { Text("Otras") }
                TextButton(enabled = !busy, onClick = {
                    proposals = emptyList()
                    order = null
                    status = ""
                }) { Text("Descartar") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    sceneName, { sceneName = it },
                    label = { Text("Guardar como escena") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(enabled = sceneName.isNotBlank(), onClick = {
                    val saved = Scenes.save(ctx, sceneName.trim(), proposals.map { Pair(it.frame, it.file) })
                    status = "Escena «${saved.name}» guardada"
                    sceneName = ""
                }) { Text("Guardar") }
            }
        }
    }
}

// ---------------------------------------------------------------- Biblioteca

@Composable
fun LibraryTab(ctx: Context, scope: CoroutineScope, config: Config, reload: () -> Unit) {
    var items by remember { mutableStateOf(Gallery.list(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Aquí quedan guardadas las imágenes generadas y las que envías a un cuadro. Reenviarlas no cuesta nada.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (status.isNotBlank()) Text(status)
        if (items.isEmpty()) Text("La biblioteca está vacía.")
        for (item in items.take(30)) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val bitmap = remember(item.file.path) { Renderer.preview(item.file, 500) }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().height(240.dp),
                        )
                    }
                    if (item.label.isNotBlank()) Text(item.label, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (frame in config.frames) {
                            OutlinedButton(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    status = try {
                                        Assistant.send(ctx, listOf(Proposal(frame, item.file, item.label))) { status = it }
                                    } catch (e: Exception) {
                                        "Error: ${e.message}"
                                    }
                                    reload()
                                    busy = false
                                }
                            }) { Text("A ${frame.name.ifBlank { "cuadro" }}") }
                        }
                        TextButton(enabled = !busy, onClick = {
                            Gallery.delete(ctx, item.file)
                            items = Gallery.list(ctx)
                        }) { Text("Borrar") }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Escenas

/** Convierte una escena guardada en envíos, emparejando cada imagen con su cuadro actual. */
fun sceneProposals(ctx: Context, scene: Scene): List<Proposal> {
    val frames = Store.load(ctx).frames.associateBy { it.id }
    val out = ArrayList<Proposal>()
    for (item in Scenes.files(ctx, scene)) {
        val frame = frames[item.first]
        if (frame != null) out.add(Proposal(frame, item.second, scene.name))
    }
    return out
}

@Composable
fun ScenesTab(ctx: Context, scope: CoroutineScope, reload: () -> Unit) {
    var scenes by remember { mutableStateOf(Scenes.list(ctx)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Las escenas se guardan desde «Pedir», tras buscar o generar. También por voz: «pon la escena Navidad».",
            style = MaterialTheme.typography.bodySmall,
        )
        if (status.isNotBlank()) Text(status)
        if (scenes.isEmpty()) Text("Todavía no hay escenas guardadas.")
        for (scene in scenes) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(scene.name, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (item in Scenes.files(ctx, scene)) {
                            val bitmap = remember(item.second.path) { Renderer.preview(item.second, 300) }
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.height(140.dp),
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                status = try {
                                    Assistant.send(ctx, sceneProposals(ctx, scene)) { status = it }
                                } catch (e: Exception) {
                                    "Error: ${e.message}"
                                }
                                reload()
                                busy = false
                            }
                        }) { Text("Aplicar") }
                        TextButton(enabled = !busy, onClick = {
                            Scenes.delete(ctx, scene.id)
                            scenes = Scenes.list(ctx)
                        }) { Text("Borrar") }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Cuadros

@Composable
fun FramesTab(ctx: Context, config: Config, change: ((Config) -> Config) -> Unit, reload: () -> Unit) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Frame?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    val runTask: (suspend () -> String) -> Unit = { task ->
        if (!busy) {
            busy = true
            scope.launch {
                status = try {
                    task()
                } catch (e: Exception) {
                    "Error: ${e.message}"
                }
                reload()
                busy = false
            }
        }
    }

    val permissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) {
            runTask { Discovery.run(ctx) { status = it } }
        } else {
            status = "Sin permiso de Bluetooth solo se detectan cuadros despiertos"
            runTask { Discovery.run(ctx) { status = it } }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                val list = if (Build.VERSION.SDK_INT >= 31) {
                    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
                }
                permissions.launch(list)
            }) { Text("Detectar cuadros") }
            OutlinedButton(onClick = {
                editing = Frame(id = UUID.randomUUID().toString(), name = "", ip = "")
            }) { Text("Añadir a mano") }
        }
        if (status.isNotBlank()) Text(status)
        Text(
            "Ponles nombres como «Izquierda» y «Derecha»: son los que se usan al pedir por voz.",
            style = MaterialTheme.typography.bodySmall,
        )

        for (frame in config.frames) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(frame.name.ifBlank { "(sin nombre)" }, style = MaterialTheme.typography.titleMedium)
                    val thumb = Pusher.thumbFile(ctx, frame.id)
                    val bitmap = remember(frame.id, thumb.lastModified()) {
                        if (thumb.exists()) Renderer.preview(thumb, 500) else null
                    }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().height(240.dp),
                        )
                    }
                    Text("IP ${frame.ip} · BLE ${frame.bleMac.ifBlank { "—" }}")
                    val battery = if (frame.battery >= 0) "${frame.battery}%" else "—"
                    val origin = if (frame.width > 0) "leído del cuadro" else "por defecto"
                    Text("${frame.targetWidth}x${frame.targetHeight} ($origin) · batería $battery")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !busy, onClick = { runTask { Pusher.probe(ctx, frame) } }) {
                            Text("Probar")
                        }
                        TextButton(onClick = { editing = frame }) { Text("Editar") }
                        TextButton(onClick = {
                            change { c -> c.copy(frames = c.frames.filter { it.id != frame.id }) }
                        }) { Text("Quitar") }
                    }
                }
            }
        }
    }

    val current = editing
    if (current != null) {
        FrameDialog(
            ctx = ctx,
            initial = current,
            onDismiss = { editing = null },
            onSave = { saved ->
                change { c ->
                    val exists = c.frames.any { it.id == saved.id }
                    val frames = if (exists) c.frames.map { if (it.id == saved.id) saved else it } else c.frames + saved
                    c.copy(frames = frames)
                }
                editing = null
            },
        )
    }
}

@Composable
fun FrameDialog(ctx: Context, initial: Frame, onDismiss: () -> Unit, onSave: (Frame) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial.name) }
    var ip by remember { mutableStateOf(initial.ip) }
    var mac by remember { mutableStateOf(initial.bleMac) }
    var scanning by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(listOf<BleDevice>()) }
    var scanNote by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cuadro") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre (p. ej. Izquierda)") }, singleLine = true)
                OutlinedTextField(ip, { ip = it }, label = { Text("IP") }, singleLine = true)
                OutlinedTextField(mac, { mac = it }, label = { Text("MAC Bluetooth") }, singleLine = true)
                TextButton(enabled = !scanning, onClick = {
                    scanning = true
                    scanNote = "Buscando…"
                    scope.launch {
                        found = BleWaker.scan(ctx)
                        scanNote = if (found.isEmpty()) {
                            "Nada encontrado: ${BleWaker.lastDetail}"
                        } else {
                            "Los marcados con ★ parecen cuadros. Acerca el móvil al cuadro: el de señal más alta suele ser el suyo."
                        }
                        scanning = false
                    }
                }) { Text("Buscar por Bluetooth") }
                if (scanNote.isNotBlank()) Text(scanNote)
                for (device in found.take(20)) {
                    TextButton(onClick = { mac = device.mac }) {
                        val star = if (device.isFrame) "★ " else ""
                        Text("$star${device.name.ifBlank { "(sin nombre)" }} · ${device.mac} · ${device.rssi} dBm")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ip.isNotBlank(),
                onClick = {
                    onSave(initial.copy(name = name.trim(), ip = ip.trim(), bleMac = mac.trim().uppercase()))
                },
            ) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

// ---------------------------------------------------------------- Ajustes

@Composable
fun SettingsTab(config: Config, change: ((Config) -> Config) -> Unit) {
    var gemini by remember { mutableStateOf(config.geminiKey) }
    val scope = rememberCoroutineScope()
    var brave by remember { mutableStateOf(config.braveKey) }
    var serper by remember { mutableStateOf(config.serperKey) }
    var checking by remember { mutableStateOf(false) }
    var textModel by remember { mutableStateOf(config.textModel) }
    var imageModel by remember { mutableStateOf(config.imageModel) }
    var note by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            gemini, { gemini = it },
            label = { Text("Clave de Gemini API (interpretar y generar)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            serper, { serper = it },
            label = { Text("Clave de Serper (buscar imágenes; prueba gratis)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            brave, { brave = it },
            label = { Text("Clave de Brave Search (alternativa, opcional)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            textModel, { textModel = it },
            label = { Text("Modelo de texto") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            imageModel, { imageModel = it },
            label = { Text("Modelo de imagen") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = {
            change {
                it.copy(
                    geminiKey = gemini.trim(),
                    braveKey = brave.trim(),
                    serperKey = serper.trim(),
                    textModel = textModel.trim().ifBlank { Config().textModel },
                    imageModel = imageModel.trim().ifBlank { Config().imageModel },
                )
            }
            note = "Guardado"
        }) { Text("Guardar") }
        OutlinedButton(enabled = !checking && gemini.isNotBlank(), onClick = {
            checking = true
            note = "Comprobando la clave de Gemini…"
            val probe = config.copy(geminiKey = gemini.trim(), textModel = textModel.trim(), imageModel = imageModel.trim())
            scope.launch {
                try {
                    val check = withContext(Dispatchers.IO) { Gemini.checkModels(probe) }
                    textModel = check.textModel
                    imageModel = check.imageModel
                    change {
                        it.copy(geminiKey = gemini.trim(), textModel = check.textModel, imageModel = check.imageModel)
                    }
                    note = check.message
                } catch (e: Exception) {
                    note = "Error: ${e.message}"
                }
                checking = false
            }
        }) { Text("Comprobar clave de Gemini") }
        val appCtx = LocalContext.current.applicationContext
        val installed = remember { SelfUpdate.installedBuild(appCtx) }
        OutlinedButton(onClick = {
            note = "Buscando actualización…"
            scope.launch {
                val info = SelfUpdate.check(appCtx)
                note = if (info == null) {
                    "No hay nada más nuevo que la compilación $installed (o no se pudo consultar GitHub)."
                } else {
                    SelfUpdate.install(appCtx, info)
                }
            }
        }) { Text("Buscar actualización (instalada: $installed)") }
        if (note.isNotBlank()) Text(note)
        Text(
            "Las claves se guardan solo en este móvil, en el almacenamiento privado de la app.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

// ---------------------------------------------------------------- Registro

@Composable
fun LogTab(ctx: Context) {
    var text by remember { mutableStateOf(Store.readLog(ctx)) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { text = Store.readLog(ctx) }) { Text("Refrescar") }
            OutlinedButton(onClick = {
                val clipboard = ctx.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Cuadros Vivos", Store.readLog(ctx)))
            }) { Text("Copiar todo") }
        }
        Text(text.ifBlank { "Sin actividad todavía." }, style = MaterialTheme.typography.bodySmall)
    }
}
