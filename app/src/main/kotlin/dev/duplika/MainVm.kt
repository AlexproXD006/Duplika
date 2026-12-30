package dev.duplika

import android.app.Application
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.duplika.engine.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

sealed interface Screen {
    data object Home : Screen
    data object Apps : Screen
    data object Settings : Screen
    data object Project : Screen
    data object Manifest : Screen
    data object Resources : Screen
    data object Code : Screen
    data object Strings : Screen
    data object Files : Screen
    data class ClassView(val ref: ClassRef) : Screen
    data class TextFile(val module: String, val path: String) : Screen
}

data class Form(
    val label: String, val pkg: String, val version: String, val count: Int = 1, val icon: IconChoice = IconChoice(),
    val freeOrientation: Boolean = false, val replaceCode: Boolean = true, val renameActions: Boolean = false,
)

data class Built(val pkg: String, val label: String, val apks: List<File>, val warnings: List<String>, val status: String = "", val installed: Boolean = false, val installing: Boolean = false)

sealed interface Build {
    data class Running(val progress: Float, val text: String, val title: String = "Creando") : Build
    data class Done(val items: List<Built>) : Build
    data class Failed(val message: String, val title: String = "No se pudo crear") : Build
}

/** Proyecto abierto y sus herramientas, que se crean solo cuando hacen falta. */
class Open(val id: String, val project: ApkProject, work: File, form: Form, val icon: Drawable?) {
    val code = CodeTool(project, File(work, "jadx"))
    var form by mutableStateOf(form)
    var edits by mutableIntStateOf(project.editCount())
    var findings by mutableStateOf<List<Finding>?>(null)
    private var res: Pair<String, ResourceTool>? = null
    private var classes: Pair<String, List<ClassRef>>? = null
    val codePath = mutableStateOf(""); val codeQuery = mutableStateOf(""); val stringQuery = mutableStateOf(""); val filePath = mutableStateOf("")

    @Synchronized fun classes(m: ApkProject.Module): List<ClassRef> {
        classes?.let { if (it.first == m.name) return it.second }
        return code.classes(m).also { classes = m.name to it }
    }
    @Synchronized fun dropClasses() { classes = null }

    @Synchronized fun resources(m: ApkProject.Module): ResourceTool {
        res?.let { if (it.first == m.name) return it.second }
        res = null
        return ResourceTool(project, m).also { res = m.name to it }
    }
    @Synchronized fun dropResources() { res = null }
    fun changed() { edits = project.editCount() }
}

class MainVm(app: Application) : AndroidViewModel(app) {
    val store = (app as DuplikaApp).store
    val stack = mutableStateListOf<Screen>(Screen.Home)
    var projects by mutableStateOf(emptyList<ProjectInfo>()); private set
    var clones by mutableStateOf(emptyList<CloneInfo>()); private set
    var open by mutableStateOf<Open?>(null); private set
    var busy by mutableStateOf<String?>(null); private set
    var build by mutableStateOf<Build?>(null)
    val messages = Channel<String>(Channel.BUFFERED)
    private var buildJob: Job? = null

    init { refresh(); viewModelScope.launch { Installer.events.collect(::onInstall) } }

    fun go(s: Screen) { stack.add(s) }
    fun back() { if (stack.size > 1) { val s = stack.removeAt(stack.lastIndex); if (s == Screen.Project) close() } }
    fun say(s: String) { messages.trySend(s) }
    fun refresh() { viewModelScope.launch { val (p, c) = withContext(Dispatchers.IO) { store.projects() to store.clones().filter { store.installed(it.packageName) } }; projects = p; clones = c } }

    /** Ejecuta trabajo de disco con indicador de espera y convierte cualquier fallo en un mensaje. */
    fun <T> task(label: String?, work: suspend () -> T, done: (T) -> Unit = {}) {
        viewModelScope.launch {
            busy = label
            val r = try { withContext(Dispatchers.IO) { runCatching { work() } } } finally { busy = null }
            r.onSuccess(done).onFailure { say(describe(it)) }
        }
    }

    fun describe(e: Throwable): String = when (e) {
        is CancellationException -> "Cancelado"
        is OutOfMemoryError -> "No hay memoria suficiente para esta operación"
        else -> e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
    }

    fun importUris(uris: List<Uri>) { if (uris.isNotEmpty()) task("Importando APK…", { store.createFromUris(uris) }) { refresh(); openProject(it) } }
    fun importInstalled(pkg: String) = task("Copiando la app…", { store.createFromInstalled(pkg) }) { stack.remove(Screen.Apps); refresh(); openProject(it) }
    fun deleteProject(id: String) = task(null, { store.delete(id) }) { refresh() }

    fun openProject(id: String) {
        close()
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        task("Abriendo…", {
            val p = store.open(id)
            val pkg = CloneSpec.suggestPackage(p.packageName) { store.installed(it) }
            Open(id, p, store.work, Form("${p.title} ${pkg.takeLastWhile { it.isDigit() }.toInt() + 1}", pkg, p.versionName), IconMaker.sourceIcon(getApplication(), p.base.file, p.packageName))
        }) { o ->
            open = o; build = null; go(Screen.Project)
            viewModelScope.launch { o.findings = withContext(Dispatchers.IO) { runCatching { Analyzer.run(o.project) }.getOrElse { listOf(Finding(Level.WARNING, "No se pudo analizar", describe(it))) } } }
        }
    }

    private fun close() { buildJob?.cancel(); open?.let { o -> open = null; viewModelScope.launch(Dispatchers.IO) { o.project.close() } }; refresh() }

    /** Identificadores para [count] clones a partir del elegido, saltando los que ya estén instalados. */
    private fun names(f: Form, original: String): List<Pair<String, String>> {
        if (f.pkg == original) return listOf(f.pkg to f.label)
        val stem = f.pkg.trimEnd { it.isDigit() }; var n = f.pkg.substring(stem.length).toIntOrNull()
        val out = arrayListOf(f.pkg to f.label)
        val word = f.label.trimEnd { it.isDigit() }; val first = f.label.substring(word.length).toIntOrNull()
        while (out.size < f.count) {
            n = (n ?: 1) + 1
            val p = "$stem$n"
            if (!store.installed(p)) out += p to if (first != null) "$word${first + out.size}" else "${f.label} ${out.size + 1}"
        }
        return out
    }

    fun startBuild() {
        val o = open ?: return; val f = o.form
        build = Build.Running(0f, "Preparando")
        buildJob = viewModelScope.launch {
            val job = coroutineContext[Job]!!
            build = try {
                withContext(Dispatchers.IO) {
                    o.dropResources()
                    val out = File(store.work, "out").apply { deleteRecursively() }
                    val names = names(f, o.project.packageName); val key = store.key()
                    val built = names.mapIndexed { i, (pkg, label) ->
                        val choice = if (names.size > 1 && f.icon.badge.toIntOrNull() != null) f.icon.copy(badge = "${f.icon.badge.toInt() + i}") else f.icon
                        val spec = CloneSpec(
                            packageName = pkg, label = label.takeIf { it.isNotBlank() && it != o.project.title }, versionName = f.version.takeIf { it.isNotBlank() && it != o.project.versionName },
                            icon = if (choice.isOriginal) null else IconSpec(IconMaker.png(IconMaker.compose(o.icon, choice))),
                            replacePackageInCode = f.replaceCode, renameActions = f.renameActions, freeOrientation = f.freeOrientation,
                        )
                        val prefix = if (names.size > 1) "Clon ${i + 1} de ${names.size} · " else ""
                        val r = CloneBuilder(o.project, spec, key, File(out, pkg), { p, t -> build = Build.Running((i + p) / names.size, prefix + t) }, { !job.isActive }).build()
                        Built(pkg, label.ifBlank { o.project.title }, r.apks, r.warnings)
                    }
                    Build.Done(built)
                }
            } catch (e: CancellationException) { null } catch (e: Throwable) { Build.Failed(describe(e)) }
        }
    }
    /** Escribe directamente en el documento elegido; si falla o se cancela, no deja un ZIP a medias. */
    fun exportSources(uri: Uri, options: ExportOptions) {
        val o = open ?: return; val title = "Descompilando"; val cr = getApplication<Application>().contentResolver
        build = Build.Running(0f, "Preparando", title)
        buildJob = viewModelScope.launch {
            val job = coroutineContext[Job]!!
            var ok = false
            build = try {
                withContext(Dispatchers.IO) {
                    o.dropResources()
                    SourceExporter(o.project, File(store.work, "export"), options, { p, t -> if (job.isActive) build = Build.Running(p, t, title) }, { !job.isActive }).export(cr.openOutputStream(uri, "wt") ?: error("No se puede escribir en ese lugar"))
                }
                ok = true; say("ZIP guardado"); null
            } catch (e: CancellationException) { null } catch (e: Throwable) { Build.Failed(describe(e), "No se pudo descompilar") }
            finally { if (!ok) withContext(NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(cr, uri) } } }
        }
    }

    fun cancelBuild() { buildJob?.cancel(); build = null }

    fun install(b: Built) {
        patch(b.pkg) { it.copy(installing = true, status = "Enviando al sistema…") }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { Installer.install(getApplication(), b.pkg, b.apks) } }
                .onFailure { e -> patch(b.pkg) { it.copy(installing = false, status = describe(e)) } }
        }
    }

    private fun patch(pkg: String, f: (Built) -> Built) { (build as? Build.Done)?.let { d -> build = Build.Done(d.items.map { if (it.pkg == pkg) f(it) else it }) } }

    private fun onInstall(e: InstallEvent) {
        when (e) {
            is InstallEvent.Done -> {
                val label = (build as? Build.Done)?.items?.firstOrNull { it.pkg == e.pkg }?.label ?: e.pkg
                patch(e.pkg) { it.copy(installing = false, installed = true, status = "Instalado") }
                val source = open?.project?.packageName.orEmpty()
                viewModelScope.launch { withContext(Dispatchers.IO) { store.registerClone(CloneInfo(e.pkg, label, source)) }; refresh() }
            }
            is InstallEvent.Failed -> patch(e.pkg) { it.copy(installing = false, status = e.message) }
            is InstallEvent.Confirm -> Unit // Lo abre la actividad.
        }
    }

    fun fileName(b: Built) = b.pkg + if (b.apks.size == 1) ".apk" else ".apks"

    /** Un solo APK se copia tal cual; si hay splits se empaquetan como .apks. */
    fun export(b: Built, out: java.io.OutputStream) {
        if (b.apks.size == 1) { b.apks[0].inputStream().use { it.copyTo(out) }; return }
        ZipOutputStream(out).use { z -> z.setLevel(0); for (f in b.apks) { z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() } }
    }

    fun shareFile(b: Built): File {
        store.share.deleteRecursively(); store.share.mkdirs()
        return File(store.share, fileName(b)).also { f -> f.outputStream().use { export(b, it) } }
    }
}
