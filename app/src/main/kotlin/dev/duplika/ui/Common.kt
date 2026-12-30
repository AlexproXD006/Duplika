package dev.duplika.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.duplika.MainVm
import dev.duplika.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val Card = RoundedCornerShape(26.dp)

@Composable
fun DuplikaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme(); val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFFB7C4FF)); else -> lightColorScheme(primary = Color(0xFF1B3BD6))
    }
    MaterialTheme(scheme, content = content)
}

@Composable
fun Root(vm: MainVm) = DuplikaTheme {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { for (m in vm.messages) snack.showSnackbar(m, withDismissAction = true, duration = SnackbarDuration.Long) }
    BackHandler(vm.stack.size > 1) { vm.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box {
            val o = vm.open
            when (val s = vm.stack.last()) {
                Screen.Home -> HomeScreen(vm)
                Screen.Apps -> AppsScreen(vm)
                Screen.Settings -> SettingsScreen(vm)
                else -> if (o != null) key(s) {
                    when (s) {
                        Screen.Manifest -> ManifestScreen(vm, o); Screen.Resources -> ResourcesScreen(vm, o); Screen.Code -> CodeScreen(vm, o)
                        Screen.Strings -> StringsScreen(vm, o); Screen.Files -> FilesScreen(vm, o)
                        is Screen.ClassView -> ClassScreen(vm, o, s.ref); is Screen.TextFile -> TextFileScreen(vm, o, s)
                        else -> ProjectScreen(vm, o)
                    }
                }
            }
            vm.busy?.let { Busy(it) }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
        }
    }
}

@Composable
private fun Busy(text: String) = Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f)).clickable(enabled = false) {}, Alignment.Center) {
    Surface(shape = Card, tonalElevation = 6.dp) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(28.dp)); Spacer(Modifier.width(20.dp)); Text(text) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, vm: MainVm?, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}, bottom: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    // Pasa por los mismos avisos (cambios sin guardar, subir de carpeta) que el gesto de atrás.
    val nav = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Column { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis); if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) } },
                navigationIcon = { if (vm != null) IconButton({ nav?.onBackPressed() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                actions = actions, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        bottomBar = bottom,
    ) { p -> Column(Modifier.padding(p).consumeWindowInsets(p).imePadding().fillMaxSize(), content = content) }
}

@Composable
fun Group(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.fillMaxWidth()) {
    if (title != null) Text(title, Modifier.padding(start = 24.dp, bottom = 8.dp, top = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Surface(shape = Card, color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) { Column(Modifier.padding(vertical = 8.dp), content = content) }
}

@Composable
fun Item(title: String, detail: String? = null, icon: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, mark: Boolean = false, onClick: (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { icon(); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (mark) MaterialTheme.colorScheme.primary else Color.Unspecified, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) { Spacer(Modifier.width(12.dp)); trailing() }
    }

@Composable fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun SwitchItem(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    Item(title, detail, trailing = { Switch(checked, onChange) }) { onChange(!checked) }

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), placeholder = { Text(hint) }, singleLine = true, shape = Card,
    leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (value.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Default.Clear, "Borrar") } },
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
)

@Composable
fun AppIcon(b: Bitmap?, size: Int = 44) = if (b != null) Image(remember(b) { b.asImageBitmap() }, null, Modifier.size(size.dp))
    else Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * .3).dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest))

/** Carga perezosa en segundo plano: null mientras carga. */
@Composable
fun <T : Any> load(vararg keys: Any?, block: suspend () -> T): State<Result<T>?> = produceState<Result<T>?>(null, *keys) { value = withContext(Dispatchers.IO) { runCatching { block() } } }

@Composable
fun <T : Any> Loaded(vm: MainVm, r: Result<T>?, content: @Composable (T) -> Unit) {
    val e = r?.exceptionOrNull()
    if (r == null) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
    else if (e != null) Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text(vm.describe(e), color = MaterialTheme.colorScheme.error) }
    else content(r.getOrThrow())
}

@Composable
fun Empty(text: String) = Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
fun Confirm(title: String, text: String, ok: String, dismiss: () -> Unit, action: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ dismiss(); action() }) { Text(ok) } }, dismissButton = { TextButton(dismiss) { Text("Cancelar") } },
)

@Composable
fun Prompt(title: String, initial: String, label: String, ok: String = "Guardar", lines: Int = 1, extra: @Composable (() -> Unit)? = null, dismiss: () -> Unit, action: (String) -> Unit) {
    var t by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Column { OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = lines == 1, maxLines = lines, keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false)); extra?.invoke() } },
        confirmButton = { TextButton({ dismiss(); action(t) }) { Text(ok) } }, dismissButton = { TextButton(dismiss) { Text("Cancelar") } },
    )
}
