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
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import app.cuadrosvivos.data.Config
import app.cuadrosvivos.data.Frame
import app.cuadrosvivos.data.Gallery
import app.cuadrosvivos.data.Scene
import app.cuadrosvivos.data.Scenes
import app.cuadrosvivos.data.Store
import app.cuadrosvivos.engine.Panel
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

// ---------------------------------------------------------------- Cuadros

@Composable
fun FramesTab(ctx: Context, config: Config, change: ((Config) -> Config) -> Unit, reload: () -> Unit) {
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf<Frame?>(null) }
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
                        TextButton(onClick = { removing = frame }) { Text("Quitar") }
                    }
                }
            }
        }
    }

    val toRemove = removing
    if (toRemove != null) {
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("¿Quitar «${toRemove.name.ifBlank { "cuadro" }}»?") },
            text = { Text("Se borra de esta app, no del cuadro. Puedes volver a detectarlo cuando quieras.") },
            confirmButton = {
                TextButton(onClick = {
                    change { c -> c.copy(frames = c.frames.filter { it.id != toRemove.id }) }
                    removing = null
                }) { Text("Quitar") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancelar") } },
        )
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
    var model by remember { mutableStateOf(initial.model) }
    var mat by remember { mutableStateOf(initial.mat) }
    var raw by remember { mutableStateOf(initial.raw) }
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
                OutlinedTextField(
                    model, { model = it },
                    label = { Text("Modelo (opcional)") },
                    placeholder = { Text(initial.modelLabel.ifBlank { "BLOOMIN8…" }) },
                    singleLine = true,
                )
                Text(
                    "Resolución ${initial.targetWidth}×${initial.targetHeight}, " +
                        (if (initial.vertical) "vertical" else "apaisado") +
                        (if (initial.width > 0) " (leída del cuadro)" else " (por defecto, hasta que el cuadro conteste)"),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = mat, onCheckedChange = { mat = it })
                    Text("  Lleva paspartú")
                }
                if (Panel.rawFor(initial.targetWidth, initial.targetHeight)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = raw, onCheckedChange = { raw = it })
                        Text("  Envío exacto, punto por punto")
                    }
                    Text(
                        "Lo preparado para tinta llega al panel sin pasar por JPEG. Compruébalo antes en Casa → «Probar envío exacto».",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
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
                    onSave(initial.copy(name = name.trim(), ip = ip.trim(), bleMac = mac.trim().uppercase(), model = model.trim(), mat = mat, raw = raw))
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
    var variants by remember { mutableStateOf(config.variants.toString()) }
    var gap by remember { mutableStateOf(config.gapCm.toString()) }
    var sync by remember { mutableStateOf(config.syncRepaint) }
    var note by remember { mutableStateOf("") }

    // Se guarda al salir de la pantalla, aunque no se pulse "Guardar".
    DisposableEffect(Unit) {
        onDispose {
            change {
                it.copy(
                    variants = (variants.trim().toIntOrNull() ?: 1).coerceIn(1, 3),
                    gapCm = (gap.trim().replace(',', '.').toFloatOrNull() ?: 23f).coerceIn(0f, 100f),
                    geminiKey = gemini.trim(),
                    braveKey = brave.trim(),
                    serperKey = serper.trim(),
                    textModel = textModel.trim().ifBlank { Config().textModel },
                    imageModel = imageModel.trim().ifBlank { Config().imageModel },
                )
            }
        }
    }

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
        OutlinedTextField(
            gap, { gap = it },
            label = { Text("Separación entre las imágenes de dos cuadros contiguos (cm)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            variants, { variants = it },
            label = { Text("Variantes por cuadro al generar (1 a 3; multiplica el coste)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Repintar los cuadros a la vez")
                Text(
                    "Al enviar a varios, los que ya están despiertos esperan al resto (45 s como mucho). " +
                        "Si da problemas, desactívalo: cada cuadro recibirá su imagen en cuanto despierte.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(
                checked = sync,
                onCheckedChange = { on ->
                    sync = on
                    change { it.copy(syncRepaint = on) }
                },
            )
        }
        Button(onClick = {
            change {
                it.copy(
                    variants = (variants.trim().toIntOrNull() ?: 1).coerceIn(1, 3),
                    gapCm = (gap.trim().replace(',', '.').toFloatOrNull() ?: 23f).coerceIn(0f, 100f),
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
