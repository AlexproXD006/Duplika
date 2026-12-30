package dev.duplika.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.duplika.*
import dev.duplika.engine.CloneSpec
import dev.duplika.engine.ExportOptions
import dev.duplika.engine.Level

@Composable
fun ProjectScreen(vm: MainVm, o: Open) {
    var tab by rememberSaveableTab(o.id)
    val f = o.form
    val invalid = CloneSpec.validatePackage(f.pkg)
    Page(o.project.title, vm, "${o.project.packageName} · ${o.project.versionName}", bottom = {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Button({ vm.startBuild() }, Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp).height(52.dp), enabled = invalid == null) {
                Text(if (f.pkg == o.project.packageName) "Crear versión modificada" else if (f.count > 1) "Crear ${f.count} clones" else "Crear clon")
            }
        }
    }) {
        PrimaryTabRow(tab, containerColor = Color.Transparent) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Clonar") })
            Tab(tab == 1, { tab = 1 }, text = { Text(if (o.edits > 0) "Avanzado (${o.edits})" else "Avanzado") })
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (tab == 0) SafeTab(vm, o, invalid) else AdvancedTab(vm, o)
        }
    }
    vm.build?.let { BuildDialog(vm, it) }
}

// La pestaña elegida se conserva al volver de un editor.
private val tabs = HashMap<String, MutableIntState>()
@Composable private fun rememberSaveableTab(id: String) = remember(id) { tabs.getOrPut(id) { mutableIntStateOf(0) } }

@Composable
private fun SafeTab(vm: MainVm, o: Open, invalid: String?) {
    val f = o.form
    val ctx = LocalContext.current
    Group("Compatibilidad") {
        val r = o.findings
        if (r == null) Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(16.dp)); Text("Analizando la app…") }
        else for (x in r) Item(x.title, x.detail, {
            val (i, c) = when (x.level) {
                Level.OK -> Icons.Default.CheckCircle to Color(0xFF2E9E5B); Level.INFO -> Icons.Default.Info to MaterialTheme.colorScheme.primary
                Level.WARNING -> Icons.Default.Warning to Color(0xFFD98A00); Level.BLOCKER -> Icons.Default.Warning to MaterialTheme.colorScheme.error
            }
            Icon(i, null, tint = c)
        })
    }
    Group("Identidad") {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val kb = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false)
            OutlinedTextField(f.label, { o.form = f.copy(label = it) }, Modifier.fillMaxWidth(), label = { Text("Nombre") }, singleLine = true, shape = RoundedCornerShape(16.dp))
            val same = f.pkg == o.project.packageName
            val taken = remember(f.pkg) { invalid == null && vm.store.installed(f.pkg) }
            OutlinedTextField(f.pkg, { o.form = f.copy(pkg = it.trim()) }, Modifier.fillMaxWidth(), label = { Text("Identificador") }, singleLine = true, shape = RoundedCornerShape(16.dp), isError = invalid != null, keyboardOptions = kb,
                supportingText = { Text(invalid ?: if (same) "Igual que el original: no será un clon. Tendrás que desinstalar el original, porque la firma es distinta." else if (taken) "Ya instalado: se actualizará si lo creaste con tu clave" else "Libre: convivirá con el original") })
            OutlinedTextField(f.version, { o.form = f.copy(version = it) }, Modifier.fillMaxWidth(), label = { Text("Versión visible") }, singleLine = true, shape = RoundedCornerShape(16.dp), keyboardOptions = kb)
        }
    }
    Group("Icono") {
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
            if (u != null) vm.task("Cargando imagen…", {
                val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, u)
                android.graphics.ImageDecoder.decodeBitmap(src) { d, info, _ -> d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE; val m = minOf(info.size.width, info.size.height); if (m > 864) d.setTargetSampleSize(m / 432) }
            }) { o.form = o.form.copy(icon = o.form.icon.copy(image = it, hue = 0f)) }
        }
        val preview = remember(f.icon) { IconMaker.preview(IconMaker.compose(o.icon, f.icon)) }
        // Cada círculo enseña en qué se convierte el color principal de este icono.
        val hue = remember(f.icon.image) { IconMaker.mainHue(IconMaker.preview(IconMaker.compose(o.icon, IconChoice(image = f.icon.image)))) }
        Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(RoundedCornerShape(20.dp))) { AppIcon(preview, 68) }
            Spacer(Modifier.width(16.dp))
            Column {
                if (hue != null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (h in listOf(0f, 45f, 90f, 135f, 180f, 225f, 270f, 315f)) {
                        val on = f.icon.hue == h
                        val c = Color.hsv((hue + h) % 360f, .75f, .9f)
                        Box(Modifier.size(36.dp).clip(CircleShape).background(c).border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                            .clickable { o.form = f.copy(icon = f.icon.copy(hue = h)) }.semantics { contentDescription = if (h == 0f) "Color original" else "Tono ${h.toInt()}" })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(f.icon.badge.isNotEmpty(), { o.form = f.copy(icon = f.icon.copy(badge = if (f.icon.badge.isEmpty()) "2" else "")) }, { Text("Número") })
                    FilterChip(f.icon.image != null, { if (f.icon.image != null) o.form = f.copy(icon = f.icon.copy(image = null)) else pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, { Text("Imagen propia") })
                }
            }
        }
    }
    Group("Opciones") {
        Item("Número de clones", if (f.count > 1) "Cada uno con su propio nombre e identificador" else null, trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ o.form = f.copy(count = f.count - 1) }, enabled = f.count > 1) { Text("−", style = MaterialTheme.typography.titleLarge) }
                Text("${f.count}", style = MaterialTheme.typography.titleMedium)
                TextButton({ o.form = f.copy(count = f.count + 1) }, enabled = f.count < 50) { Text("+", style = MaterialTheme.typography.titleLarge) }
            }
        })
        SwitchItem("Rotación libre", "Quita el bloqueo de orientación y permite pantalla dividida", f.freeOrientation) { o.form = f.copy(freeOrientation = it) }
        SwitchItem("Adaptar el código al nuevo identificador", "Recomendado. Desactívalo si el clon se cierra o su servidor no lo reconoce", f.replaceCode) { o.form = f.copy(replaceCode = it) }
        SwitchItem("Separar acciones internas", "Evita que original y clon respondan a los mismos avisos. Solo si notas interferencias", f.renameActions) { o.form = f.copy(renameActions = it) }
    }
}

@Composable
private fun AdvancedTab(vm: MainVm, o: Open) {
    var reset by remember { mutableStateOf(false) }; var ask by remember { mutableStateOf(false) }; var opts by remember { mutableStateOf(ExportOptions()) }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u -> if (u != null) vm.exportSources(u, opts) }
    Text("Los cambios se guardan aparte y se aplican al crear el clon. El APK original no se toca y todo se puede deshacer.", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Group {
        Item("Manifiesto", "Permisos, componentes, opciones y XML completo", { Icon(Icons.Default.Lock, null) }, { Chevron() }) { vm.go(Screen.Manifest) }
        Item("Recursos", "Textos, colores, medidas y valores de la interfaz", { Icon(Icons.Default.Edit, null) }, { Chevron() }) { vm.go(Screen.Resources) }
        Item("Código", "Ver en Java y editar en smali cualquier clase", { Icon(Icons.Default.Build, null) }, { Chevron() }) { vm.go(Screen.Code) }
        Item("Textos del código", "Buscar y cambiar cadenas: direcciones, claves, mensajes", { Icon(Icons.Default.Search, null) }, { Chevron() }) { vm.go(Screen.Strings) }
        Item("Archivos", "Explorar, extraer, sustituir, añadir o borrar", { Icon(Icons.AutoMirrored.Filled.List, null) }, { Chevron() }) { vm.go(Screen.Files) }
    }
    Group {
        Item("Descargar código en ZIP", "La app descompilada: Java legible, smali, manifiesto y recursos", { Icon(Icons.Default.Share, null, tint = MaterialTheme.colorScheme.primary) }, { Chevron() }) { ask = true }
    }
    if (ask) AlertDialog({ ask = false }, title = { Text("Descargar código") }, text = {
        Column {
            for ((v, t, d) in listOf(Triple(false, "Solo el código de la app", "Más rápido y fácil de leer"), Triple(true, "Todo, con librerías", "Puede tardar varios minutos. Elígelo si la app está ofuscada")))
                Item(t, d, { RadioButton(opts.libraries == v, null) }) { opts = opts.copy(libraries = v) }
            Item("Incluir smali", "El código exacto, además del Java", { Checkbox(opts.smali, null) }) { opts = opts.copy(smali = !opts.smali) }
        }
    }, confirmButton = { TextButton({ ask = false; zip.launch("${o.project.packageName}-${o.project.versionName}-codigo.zip") }) { Text("Elegir dónde") } }, dismissButton = { TextButton({ ask = false }) { Text("Cancelar") } })
    if (o.edits > 0) OutlinedButton({ reset = true }, Modifier.fillMaxWidth()) { Text("Deshacer todos los cambios (${o.edits})") }
    if (reset) Confirm("Deshacer todo", "Se descartan los ${o.edits} cambios de este proyecto.", "Deshacer", { reset = false }) { vm.task("Restaurando…", { o.project.revertAll(); o.dropResources() }) { o.changed() } }
}

@Composable
private fun BuildDialog(vm: MainVm, b: Build) {
    val ctx = LocalContext.current; val act = LocalActivity.current
    if (b is Build.Running) DisposableEffect(Unit) {
        act?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { act?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    var saving by remember { mutableStateOf<Built?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u ->
        val x = saving; saving = null
        if (u != null && x != null) vm.task("Guardando…", { ctx.contentResolver.openOutputStream(u)!!.use { vm.export(x, it) } }) { vm.say("Guardado") }
    }
    AlertDialog(
        onDismissRequest = { if (b !is Build.Running) vm.build = null },
        title = { Text(when (b) { is Build.Running -> b.title; is Build.Done -> if (b.items.size > 1) "${b.items.size} clones listos" else "Listo"; is Build.Failed -> b.title }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (b) {
                    is Build.Running -> { LinearProgressIndicator({ b.progress }, Modifier.fillMaxWidth()); Text(b.text, style = MaterialTheme.typography.bodyMedium) }
                    is Build.Failed -> Text(b.message)
                    is Build.Done -> b.items.forEach { x ->
                        Column {
                            Text(x.label, style = MaterialTheme.typography.titleMedium)
                            Text("${x.pkg} · ${x.apks.sumOf { it.length() } / 1_000_000} MB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            x.warnings.forEach { Text("Aviso: $it", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD98A00)) }
                            if (x.status.isNotEmpty()) Text(x.status, style = MaterialTheme.typography.bodySmall, color = if (x.installed) Color(0xFF2E9E5B) else MaterialTheme.colorScheme.onSurface)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Button({
                                    if (x.installed) ctx.packageManager.getLaunchIntentForPackage(x.pkg)?.let { ctx.startActivity(it) } ?: vm.say("Este clon no tiene pantalla de inicio")
                                    else if (!Installer.allowed(ctx)) { vm.say("Activa el permiso para instalar apps y vuelve"); ctx.startActivity(Installer.permissionIntent(ctx)) }
                                    else vm.install(x)
                                }, enabled = !x.installing) { Text(if (x.installed) "Abrir" else "Instalar") }
                                Spacer(Modifier.weight(1f))
                                TextButton({ saving = x; save.launch(vm.fileName(x)) }) { Text("Guardar") }
                                IconButton({
                                    vm.task("Preparando…", { vm.shareFile(x) }) { file ->
                                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                                    }
                                }) { Icon(Icons.Default.Share, "Compartir") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { if (b is Build.Running) TextButton({ vm.cancelBuild() }) { Text("Cancelar") } else TextButton({ vm.build = null }) { Text("Cerrar") } },
    )
}
