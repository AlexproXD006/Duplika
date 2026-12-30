package dev.duplika.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.duplika.*
import dev.duplika.engine.*
import kotlinx.coroutines.delay

/** Selector de módulo; solo aparece si la app está dividida en varias partes. */
@Composable
private fun ModulePicker(o: Open, value: ApkProject.Module, onChange: (ApkProject.Module) -> Unit) {
    if (o.project.modules.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in o.project.modules) FilterChip(m === value, { onChange(m) }, { Text(m.name) })
    }
}

// ---------------------------------------------------------------- Manifiesto

@Composable
fun ManifestScreen(vm: MainVm, o: Open) {
    var rev by remember { mutableIntStateOf(0) }; var tab by remember { mutableIntStateOf(0) }; var q by remember { mutableStateOf("") }; var add by remember { mutableStateOf(false) }
    val ed by load(rev) { ManifestEditor(o.project, o.project.base).let { Triple(it, it.permissions(), it.components()) } }
    fun act(f: () -> Unit) = vm.task(null, { synchronized(o) { f() } }) { o.changed(); rev++ }
    Page("Manifiesto", vm, actions = { TextButton({ vm.go(Screen.TextFile("base", ApkProject.MANIFEST)) }) { Text("XML") } }) {
        PrimaryScrollableTabRow(tab, edgePadding = 8.dp, containerColor = Color.Transparent) { listOf("Permisos", "Componentes", "Opciones").forEachIndexed { i, t -> Tab(tab == i, { tab = i; q = "" }, text = { Text(t) }) } }
        Loaded(vm, ed) { (e, perms, comps) ->
            when (tab) {
                0 -> LazyColumn(contentPadding = PaddingValues(bottom = 64.dp)) {
                    item { Item("Añadir permiso", null, { Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary) }) { add = true } }
                    item { Text("Si quitas un permiso que la app da por hecho, puede cerrarse al usarlo.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(perms, { it }) { p -> Item(p.substringAfterLast('.'), p, trailing = { IconButton({ act { e.removePermission(p) } }) { Icon(Icons.Default.Delete, "Quitar") } }) }
                }
                1 -> Column {
                    SearchField(q, "Buscar componente") { q = it }
                    val names = mapOf("activity" to "Pantalla", "activity-alias" to "Alias", "service" to "Servicio", "receiver" to "Receptor", "provider" to "Proveedor")
                    var sel by remember { mutableStateOf<Component?>(null) }
                    LazyColumn(contentPadding = PaddingValues(bottom = 64.dp)) {
                        items(comps.filter { it.name.contains(q, true) }) { c ->
                            Item(c.name.substringAfterLast('.'), "${names[c.tag]}${if (c.launcher) " de inicio" else ""}${if (c.exported == true) " · accesible desde otras apps" else ""}\n${c.name}",
                                trailing = { Switch(c.enabled, { act { e.setEnabled(c, it) } }) }) { sel = c }
                        }
                    }
                    sel?.let { c -> AlertDialog({ sel = null }, title = { Text(c.name.substringAfterLast('.')) }, text = { SwitchItem("Accesible desde otras apps", "android:exported", c.exported == true) { v -> sel = null; act { e.setExported(c, v) } } }, confirmButton = { TextButton({ sel = null }) { Text("Cerrar") } }) }
                }
                else -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    for ((a, t, d) in listOf(Triple(Attr.debuggable, "Depurable", "Permite conectar un depurador y ver sus datos por ADB"), Triple(Attr.allowBackup, "Copia de seguridad", "Incluye los datos de la app en las copias"), Triple(Attr.usesCleartextTraffic, "Tráfico HTTP sin cifrar", "Permite conexiones http://"), Triple(Attr.largeHeap, "Memoria ampliada", "Más memoria para la app")))
                        SwitchItem(t, d + if (e.flag(a) == null) " · sin definir en la app" else "", e.flag(a) ?: (a == Attr.allowBackup)) { v -> act { e.setFlag(a, v) } }
                }
            }
        }
    }
    if (add) Prompt("Añadir permiso", "android.permission.", "Nombre completo", "Añadir", dismiss = { add = false }) { p -> act { ManifestEditor(o.project, o.project.base).addPermission(p.trim()) } }
}

// ---------------------------------------------------------------- Recursos

@Composable
fun ResourcesScreen(vm: MainVm, o: Open) {
    var mod by remember { mutableStateOf(o.project.base) }; var type by remember { mutableStateOf("string") }; var q by remember { mutableStateOf("") }; var rev by remember { mutableIntStateOf(0) }
    var sel by remember { mutableStateOf<ResItem?>(null) }
    val names = mapOf("string" to "Textos", "color" to "Colores", "bool" to "Sí/No", "integer" to "Números", "dimen" to "Medidas", "drawable" to "Imágenes", "mipmap" to "Iconos", "layout" to "Diseños", "xml" to "XML")
    val types by load(mod) { o.resources(mod).types().keys.let { k -> names.keys.filter { it in k } } }
    val found by load(mod, type, q, rev) { delay(250); o.resources(mod).items(type, q) }
    Page("Recursos", vm) {
        ModulePicker(o, mod) { mod = it }
        SearchField(q, "Nombre o contenido") { q = it }
        Loaded(vm, types) { ts ->
            Column {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (t in ts) FilterChip(t == type, { type = t }, { Text(names[t]!!) }) }
                Loaded(vm, found) { list ->
                    if (list.isEmpty()) Empty("Nada que mostrar") else LazyColumn(contentPadding = PaddingValues(bottom = 64.dp)) {
                        items(list) { r ->
                            val file = r.type in setOf("drawable", "mipmap", "layout", "xml") && r.value.startsWith("res/")
                            Item(r.value.ifEmpty { "(vacío)" }, r.name + if (r.qualifiers.isEmpty()) "" else " · ${r.qualifiers.trimStart('-')}", mark = r.edited,
                                icon = if (r.type == "color" && r.value.startsWith("#")) ({ val c = runCatching { Color(android.graphics.Color.parseColor(r.value)) }.getOrDefault(Color.Transparent); Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(c)) }) else null) {
                                if (file && r.value.endsWith(".xml")) vm.go(Screen.TextFile(mod.name, r.value)) else sel = r
                            }
                        }
                        if (list.size >= 500) item { Empty("Se muestran 500. Afina la búsqueda para ver el resto.") }
                    }
                }
            }
        }
    }
    sel?.let { r ->
        Prompt(r.name, r.value, if (r.qualifiers.isEmpty()) "Valor" else "Valor (${r.qualifiers.trimStart('-')})", lines = if (r.type == "string") 8 else 1,
            extra = if (r.edited) ({ TextButton({ sel = null; vm.task(null, { o.resources(mod).revert(r) }) { o.changed(); rev++ } }) { Text("Restaurar original") } }) else null,
            dismiss = { sel = null }) { v -> vm.task(null, { o.resources(mod).edit(r, v) }) { o.changed(); rev++ } }
    }
}

// ---------------------------------------------------------------- Código

@Composable
fun CodeScreen(vm: MainVm, o: Open) {
    var mod by remember { mutableStateOf(o.project.base) }
    // Se recuerda la carpeta al volver de una clase.
    var path by remember { o.codePath }; var q by remember { o.codeQuery }
    val all by load(mod) { o.classes(mod) }
    val edited = o.project.smaliEdits[mod.name].orEmpty().keys.toSet()
    BackHandler(path.isNotEmpty() && q.isEmpty()) { path = path.dropLast(1).substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } }
    Page("Código", vm, if (path.isEmpty()) null else path.dropLast(1).replace('/', '.')) {
        ModulePicker(o, mod) { mod = it; path = "" }
        SearchField(q, "Buscar clase") { q = it }
        Loaded(vm, all) { list ->
            val key = q.replace('.', '/')
            val (dirs, classes) = remember(list, path, key) {
                if (key.isNotEmpty()) emptyList<Pair<String, Int>>() to list.asSequence().filter { it.descriptor.contains(key, true) }.take(500).toList()
                else {
                    val here = list.filter { it.descriptor.startsWith("L$path") }
                    val d = here.mapNotNull { c -> c.descriptor.substring(path.length + 1).let { r -> r.indexOf('/').let { if (it < 0) null else r.substring(0, it) } } }.groupingBy { it }.eachCount().toList().sortedBy { it.first }
                    d to here.filter { it.descriptor.indexOf('/', path.length + 1) < 0 }
                }
            }
            if (dirs.isEmpty() && classes.isEmpty()) Empty(if (list.isEmpty()) "Esta parte no contiene código" else "Sin resultados") else LazyColumn(contentPadding = PaddingValues(bottom = 64.dp)) {
                items(dirs) { (d, n) -> Item(d, "$n clases", { Icon(Icons.AutoMirrored.Filled.List, null, tint = MaterialTheme.colorScheme.primary) }, { Chevron() }) { path = "$path$d/" } }
                items(classes) { c -> Item(c.javaName.substringAfterLast('.'), if (key.isNotEmpty()) c.javaName else null, mark = c.descriptor in edited) { vm.go(Screen.ClassView(c)) } }
            }
        }
    }
}

@Composable
fun ClassScreen(vm: MainVm, o: Open, c: ClassRef) {
    var tab by remember { mutableIntStateOf(0) }; var rev by remember { mutableIntStateOf(0) }; var saved by remember { mutableIntStateOf(0) }
    val st = remember { EditorState() }
    var leave by remember { mutableStateOf<(() -> Unit)?>(null) }
    val java by load(rev, saved) { o.code.java(c) }; val smali by load(rev) { o.code.smali(c) }
    val edited = remember(rev, saved) { o.project.smaliEdits[c.module]?.containsKey(c.descriptor) == true }
    BackHandler(tab == 1 && st.dirty) { leave = { vm.back() } }
    Page(c.javaName.substringAfterLast('.'), vm, c.javaName.substringBeforeLast('.', ""), actions = {
        if (tab == 1) {
            if (edited) TextButton({ vm.task(null, { o.code.revertSmali(c) }) { o.changed(); rev++ } }) { Text("Restaurar") }
            TextButton({ val t = st.text; vm.task("Comprobando…", { o.code.saveSmali(c, t) }) { o.changed(); st.dirty = false; saved++; vm.say("Guardado. Se aplicará al crear el clon.") } }, enabled = st.dirty) { Text("Guardar") }
        }
    }) {
        PrimaryTabRow(tab, containerColor = Color.Transparent) {
            Tab(tab == 0, { if (st.dirty) leave = { st.dirty = false; tab = 0 } else tab = 0 }, text = { Text("Java (lectura)") }); Tab(tab == 1, { if (tab != 1) rev++; tab = 1 }, text = { Text("Smali (editable)") })
        }
        if (tab == 0) Loaded(vm, java) { CodeEditor(it, Syntax.JAVA, false, remember { EditorState() }, vm::say) }
        else Loaded(vm, smali) { CodeEditor(it, Syntax.SMALI, true, st, vm::say) }
    }
    leave?.let { a -> Confirm("Cambios sin guardar", "Si sales ahora se pierden.", "Descartar", { leave = null }, a) }
}

@Composable
fun StringsScreen(vm: MainVm, o: Open) {
    var q by remember { o.stringQuery }; var rev by remember { mutableIntStateOf(0) }; var sel by remember { mutableStateOf<String?>(null) }
    val hits by load(q) { if (q.length < 2) emptyList() else { delay(400); val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]; o.code.searchStrings(q, cancelled = { job?.isActive == false }) } }
    val edits = remember(rev) { o.project.stringEdits.toMap() }
    Page("Textos del código", vm) {
        SearchField(q, "https://, api, nombre…") { q = it }
        LazyColumn(contentPadding = PaddingValues(bottom = 64.dp)) {
            if (q.length < 2) {
                if (edits.isEmpty()) item { Empty("Escribe al menos dos letras para buscar entre las cadenas del código") }
                items(edits.toList()) { (k, v) -> Item(v, "Antes: $k", mark = true) { sel = k } }
            } else {
                val r = hits
                if (r == null) item { Box(Modifier.fillMaxWidth().padding(32.dp), androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() } }
                else if (r.isFailure) item { Empty(vm.describe(r.exceptionOrNull()!!)) }
                else {
                    val l = r.getOrThrow(); if (l.isEmpty()) item { Empty("Sin resultados") }
                    items(l) { h -> Item(edits[h.text] ?: h.text, edits[h.text]?.let { "Antes: ${h.text}" }, mark = h.text in edits) { sel = h.text } }
                    if (l.size >= 300) item { Empty("Se muestran 300. Afina la búsqueda.") }
                }
            }
        }
    }
    sel?.let { s ->
        val uses by load(s) { o.code.usages(s) }
        Prompt("Cambiar texto", edits[s] ?: s, "Nuevo valor", lines = 6, extra = {
            if (s in edits) TextButton({ sel = null; vm.task(null, { o.code.setString(s, null) }) { o.changed(); rev++ } }) { Text("Restaurar original") }
            val u = uses?.getOrNull()
            Text(if (u == null) "Buscando dónde se usa…" else "Se usa en:", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            u?.take(5)?.forEach { c -> Text(c.javaName, Modifier.fillMaxWidth().clickable { sel = null; vm.go(Screen.ClassView(c)) }.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }, dismiss = { sel = null }) { v -> vm.task(null, { o.code.setString(s, v) }) { o.changed(); rev++ } }
    }
}

// ---------------------------------------------------------------- Archivos

private val TEXT = setOf("xml", "json", "txt", "html", "js", "css", "properties", "md", "cfg", "ini", "csv", "yml", "yaml", "version", "kotlin_module", "pro", "svg", "lua", "mf")
private val IMAGE = setOf("png", "jpg", "jpeg", "webp", "gif")
private fun size(n: Long) = if (n < 1024) "$n B" else if (n < 1048576) "${n / 1024} KB" else "%.1f MB".format(n / 1048576.0)

@Composable
fun FilesScreen(vm: MainVm, o: Open) {
    var mod by remember { mutableStateOf(o.project.base) }; var path by remember { o.filePath }; var q by remember { mutableStateOf("") }; var rev by remember { mutableIntStateOf(0) }
    var sel by remember { mutableStateOf<FileInfo?>(null) }; var addTo by remember { mutableStateOf<Pair<android.net.Uri, String>?>(null) }
    val ctx = LocalContext.current; val cr = ctx.contentResolver
    val files by load(mod, rev, o.edits) { o.project.files(mod) }
    val add = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) { val n = cr.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }; addTo = u to path + (n ?: "archivo") }
    }
    BackHandler(path.isNotEmpty() && q.isEmpty()) { path = path.dropLast(1).substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } }
    Page("Archivos", vm, path.ifEmpty { null }, actions = { IconButton({ add.launch(arrayOf("*/*")) }) { Icon(Icons.Default.Add, "Añadir archivo") } }) {
        ModulePicker(o, mod) { mod = it; path = "" }
        SearchField(q, "Buscar archivo") { q = it }
        Loaded(vm, files) { all ->
            val (dirs, here) = remember(all, path, q) {
                if (q.isNotEmpty()) emptyList<Pair<String, Int>>() to all.asSequence().filter { it.path.contains(q, true) }.take(500).toList()
                else { val h = all.filter { it.path.startsWith(path) }; h.mapNotNull { f -> f.path.substring(path.length).let { r -> r.indexOf('/').let { if (it < 0) null else r.substring(0, it) } } }.groupingBy { it }.eachCount().toList() to h.filter { it.path.indexOf('/', path.length) < 0 } }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 64.dp)) {
                items(dirs) { (d, n) -> Item(d, "$n archivos", { Icon(Icons.AutoMirrored.Filled.List, null, tint = MaterialTheme.colorScheme.primary) }, { Chevron() }) { path = "$path$d/" } }
                items(here) { f ->
                    val st = when (f.state) { FileState.ORIGINAL -> ""; FileState.MODIFIED -> " · modificado"; FileState.ADDED -> " · añadido"; FileState.DELETED -> " · borrado" }
                    Item(if (q.isEmpty()) f.path.substringAfterLast('/') else f.path, size(f.size) + st, mark = f.state != FileState.ORIGINAL) { sel = f }
                }
            }
        }
    }
    addTo?.let { (u, p) -> Prompt("Añadir archivo", p, "Ruta dentro del APK", "Añadir", dismiss = { addTo = null }) { dst -> vm.task("Añadiendo…", { o.project.write(mod, dst, cr.openInputStream(u)!!.use { it.readBytes() }) }) { o.dropResources(); o.changed(); rev++ } } }
    sel?.let { f -> FileSheet(vm, o, mod, f, { sel = null }) { o.changed(); rev++ } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileSheet(vm: MainVm, o: Open, m: ApkProject.Module, f: FileInfo, close: () -> Unit, changed: () -> Unit) {
    val cr = LocalContext.current.contentResolver; val ext = f.path.substringAfterLast('.').lowercase()
    fun reload() { if (f.path == ApkProject.ARSC) o.dropResources(); if (ApkProject.DEX.matches(f.path)) o.dropClasses(); changed(); close() }
    val out = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> if (u != null) vm.task("Extrayendo…", { cr.openOutputStream(u)!!.use { it.write(o.project.read(m, f.path) ?: error("El archivo está borrado")) } }) { vm.say("Guardado"); close() } }
    val put = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.task("Sustituyendo…", { o.project.write(m, f.path, cr.openInputStream(u)!!.use { it.readBytes() }) }) { reload() } }
    ModalBottomSheet(close) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState())) {
            Text(f.path, Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleMedium)
            val deleted = f.state == FileState.DELETED
            if (!deleted && ext in IMAGE) { val b by load(f) { o.project.read(m, f.path)!!.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: error("") }; b?.getOrNull()?.let { Box(Modifier.fillMaxWidth().padding(16.dp), androidx.compose.ui.Alignment.Center) { AppIcon(it, 160) } } }
            else if (!deleted && ext !in TEXT && f.size < 8_000_000) {
                val hex by load(f) { o.project.read(m, f.path)!!.take(128).chunked(16).joinToString("\n") { r -> r.joinToString(" ") { "%02x".format(it) } } }
                Text(hex?.getOrNull().orEmpty(), Modifier.horizontalScroll(rememberScrollState()).padding(20.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            if (!deleted && (ext in TEXT || f.path == ApkProject.MANIFEST)) Item("Abrir y editar", icon = { Icon(Icons.Default.Edit, null) }) { close(); vm.go(Screen.TextFile(m.name, f.path)) }
            if (!deleted) { Item("Extraer una copia", icon = { Icon(Icons.Default.Share, null) }) { out.launch(f.path.substringAfterLast('/')) }; Item("Sustituir por otro archivo", icon = { Icon(Icons.Default.Refresh, null) }) { put.launch(arrayOf("*/*")) } }
            if (f.state != FileState.ORIGINAL) Item("Restaurar original", icon = { Icon(Icons.Default.Clear, null) }) { vm.task(null, { o.project.revert(m, f.path) }) { reload() } }
            else if (f.path != ApkProject.MANIFEST) Item("Borrar del APK", icon = { Icon(Icons.Default.Delete, null) }) { vm.task(null, { o.project.delete(m, f.path) }) { reload() } }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun TextFileScreen(vm: MainVm, o: Open, s: Screen.TextFile) {
    val m = o.project.module(s.module); val st = remember { EditorState() }; var rev by remember { mutableIntStateOf(0) }; var saved by remember { mutableIntStateOf(0) }; var leave by remember { mutableStateOf(false) }
    val doc by load(rev) {
        val b = o.project.read(m, s.path) ?: error("El archivo está borrado")
        if (CloneBuilder.isBinaryXml(b)) o.resources(m).decodeXml(s.path) to true
        else { require(b.size < 3_000_000) { "Demasiado grande para editarlo aquí: extráelo y sustitúyelo" }; String(b) to false }
    }
    val edited = remember(rev, saved) { o.project.state(m, s.path) != FileState.ORIGINAL }
    BackHandler(st.dirty) { leave = true }
    Page(s.path.substringAfterLast('/'), vm, s.path, actions = {
        if (edited) TextButton({ vm.task(null, { o.project.revert(m, s.path) }) { o.changed(); rev++ } }) { Text("Restaurar") }
        TextButton({
            val t = st.text; val bin = doc?.getOrNull()?.second == true
            vm.task("Compilando…", { o.project.write(m, s.path, if (bin) o.resources(m).encodeXml(s.path, t) else t.toByteArray()) }) { o.changed(); st.dirty = false; saved++; vm.say("Guardado. Se aplicará al crear el clon.") }
        }, enabled = st.dirty) { Text("Guardar") }
    }) { Loaded(vm, doc) { (t, bin) -> CodeEditor(t, if (bin || s.path.endsWith(".xml") || s.path.endsWith(".html")) Syntax.XML else Syntax.NONE, true, st, vm::say) } }
    if (leave) Confirm("Cambios sin guardar", "Si sales ahora se pierden.", "Descartar", { leave = false }) { vm.back() }
}
