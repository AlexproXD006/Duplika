package dev.duplika.ui

import android.content.pm.ApplicationInfo
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.duplika.*

@Composable
fun HomeScreen(vm: MainVm) {
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.importUris(it) }
    var remove by remember { mutableStateOf<ProjectInfo?>(null) }
    Page("Duplika", null, actions = { IconButton({ vm.go(Screen.Settings) }) { Icon(Icons.Default.Settings, "Ajustes") } }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Group("Clonar una app") {
                Item("App instalada", "La forma más segura: incluye todas sus partes", { Icon(Icons.Default.Star, null, tint = MaterialTheme.colorScheme.primary) }, { Chevron() }) { vm.go(Screen.Apps) }
                Item("Archivo APK", ".apk, .apks, .xapk o .apkm. Puedes elegir varios splits a la vez", { Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary) }, { Chevron() }) { pick.launch(arrayOf("*/*")) }
            }
            if (vm.projects.isNotEmpty()) Group("Proyectos") {
                for (p in vm.projects) {
                    val icon by load(p.id) { BitmapFactory.decodeFile(p.icon.path) ?: error("") }
                    Item(p.title, "${p.packageName} · ${p.version}", { AppIcon(icon?.getOrNull()) }, { IconButton({ remove = p }) { Icon(Icons.Default.Delete, "Borrar proyecto") } }) { vm.openProject(p.id) }
                }
            }
            if (vm.clones.isNotEmpty()) Group("Clones instalados") {
                for (c in vm.clones) {
                    val icon by load(c.packageName) { IconMaker.square(ctx.packageManager.getApplicationIcon(c.packageName), 132) }
                    Item(c.label, c.packageName, { AppIcon(icon?.getOrNull()) }, { IconButton({ Installer.uninstall(ctx, c.packageName) }) { Icon(Icons.Default.Delete, "Desinstalar") } }) {
                        ctx.packageManager.getLaunchIntentForPackage(c.packageName)?.let { ctx.startActivity(it) } ?: vm.say("Este clon no tiene pantalla de inicio")
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().height(24.dp))
        }
    }
    remove?.let { p -> Confirm("Borrar proyecto", "Se borran la copia del APK y los cambios de «${p.title}». Los clones ya instalados no se tocan.", "Borrar", { remove = null }) { vm.deleteProject(p.id) } }
}

private class AppRow(val pkg: String, val label: String, val system: Boolean, val splits: Int)

@Composable
fun AppsScreen(vm: MainVm) {
    val ctx = LocalContext.current; val pm = ctx.packageManager
    var q by remember { mutableStateOf("") }; var system by remember { mutableStateOf(false) }
    val apps by load { pm.getInstalledApplications(0).filter { it.packageName != ctx.packageName }.map { AppRow(it.packageName, it.loadLabel(pm).toString(), it.flags and ApplicationInfo.FLAG_SYSTEM != 0, it.splitSourceDirs?.size ?: 0) }.sortedBy { it.label.lowercase() } }
    Page("Elegir app", vm) {
        SearchField(q, "Nombre o identificador") { q = it }
        Row(Modifier.padding(horizontal = 16.dp)) { FilterChip(system, { system = !system }, { Text("Incluir apps del sistema") }) }
        Loaded(vm, apps) { all ->
            val shown = all.filter { (system || !it.system) && (it.label.contains(q, true) || it.pkg.contains(q, true)) }
            LazyColumn(contentPadding = PaddingValues(bottom = 48.dp)) {
                items(shown, { it.pkg }) { a ->
                    val icon by load(a.pkg) { IconMaker.square(pm.getApplicationIcon(a.pkg), 132) }
                    Item(a.label, a.pkg + if (a.splits > 0) " · ${a.splits + 1} partes" else "", { AppIcon(icon?.getOrNull()) }) { vm.importInstalled(a.pkg) }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(vm: MainVm) {
    val ctx = LocalContext.current; val cr = ctx.contentResolver
    var pass by remember { mutableStateOf("") }; var mode by remember { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-pkcs12")) { u ->
        val p = pass; pass = ""
        if (u != null) vm.task("Guardando…", { cr.openOutputStream(u)!!.use { vm.store.exportKey(it, p.toCharArray()) } }) { vm.say("Clave guardada") }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        val p = pass; pass = ""
        if (u != null) vm.task("Importando…", { try { cr.openInputStream(u)!!.use { vm.store.importKey(it, p.toCharArray()) } } catch (e: java.io.IOException) { error("Contraseña incorrecta o fichero no válido") } }) { vm.say("Clave importada") }
    }
    Page("Ajustes", vm) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Group("Clave de firma") {
                Text("Todos tus clones se firman con esta clave. Guarda una copia: sin ella no podrás actualizar los clones si cambias de móvil o reinstalas Duplika.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Item("Guardar copia", "Fichero .p12 protegido con contraseña", trailing = { Chevron() }) { mode = "save" }
                Item("Usar otra clave", "Sustituye la actual por la de un fichero .p12", trailing = { Chevron() }) { mode = "load" }
            }
            Group("Instalación") {
                Item("Permiso para instalar apps", if (Installer.allowed(ctx)) "Concedido" else "Sin conceder: toca para activarlo", trailing = { Chevron() }) { ctx.startActivity(Installer.permissionIntent(ctx)) }
                Text("Si el móvil bloquea la instalación, desactiva Ajustes > Seguridad y privacidad > Bloqueador automático.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Group("Código abierto") {
                Item("Motor DEX y clonado", "Propio, escrito para Duplika")
                Item("JADX 1.5.6", "Descompilador a Java · Apache 2.0"); Item("ARSCLib 1.4.0", "Recursos, manifiesto y smali · Apache 2.0")
                Item("apksig", "Firma de APK · Apache 2.0"); Item("Jetpack Compose y Kotlin", "Apache 2.0"); Item("Gson y SLF4J", "Apache 2.0 y MIT")
            }
            Spacer(Modifier.navigationBarsPadding().height(24.dp))
        }
    }
    if (mode.isNotEmpty()) AlertDialog(
        onDismissRequest = { mode = "" }, title = { Text(if (mode == "save") "Contraseña para la copia" else "Contraseña del fichero") },
        text = {
            Column {
                if (mode == "load") Text("Los clones ya instalados con la clave actual no podrán actualizarse con la nueva.", Modifier.padding(bottom = 12.dp))
                OutlinedTextField(pass, { pass = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(), label = { Text("Contraseña") }, supportingText = { if (mode == "save") Text("Mínimo 6 caracteres") })
            }
        },
        confirmButton = { TextButton({ val m = mode; mode = ""; if (m == "save") save.launch("duplika-firma.p12") else load.launch(arrayOf("*/*")) }, enabled = mode == "load" || pass.length >= 6) { Text("Continuar") } },
        dismissButton = { TextButton({ mode = ""; pass = "" }) { Text("Cancelar") } },
    )
}
