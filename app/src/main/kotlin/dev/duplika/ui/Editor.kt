package dev.duplika.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

enum class Syntax(val rx: Regex) {
    JAVA(Regex("""(?<s>"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*')|(?<c>//[^\n]*|/\*[\s\S]*?\*/)|(?<k>\b(?:abstract|assert|boolean|break|byte|case|catch|char|class|continue|default|do|double|else|enum|extends|final|finally|float|for|if|implements|import|instanceof|int|interface|long|native|new|null|package|private|protected|public|return|short|static|super|switch|synchronized|this|throw|throws|true|false|try|void|volatile|while)\b)|(?<t>@\w+)""")),
    SMALI(Regex("""(?<s>"(?:[^"\\\n]|\\.)*")|(?<c>#[^\n]*)|(?<k>(?m)^\s*(?:\.[a-z-]+|[a-z][a-z0-9/-]+(?=\s|$)))|(?<t>L[\w/$]+;|(?<=\s):\w+)""")),
    XML(Regex("""(?<s>"[^"]*"|'[^']*')|(?<c><!--[\s\S]*?-->)|(?<k></?[\w.:-]+|/?>)|(?<t>[\w.:]+(?==))""")),
    NONE(Regex("""(?<s>\b\B)(?<c>)(?<k>)(?<t>)"""));
}

/** EditText nativo: con ficheros de miles de líneas es mucho más fluido que un campo de texto de Compose. */
class CodeView(ctx: Context) : EditText(ctx) {
    private var syntax = Syntax.NONE; private var colors = IntArray(4); private var loading = false
    var onEdit: () -> Unit = {}

    init {
        typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); background = null; gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        typeface = Typeface.MONOSPACE; setHorizontallyScrolling(true); isVerticalScrollBarEnabled = true
        val p = (16 * resources.displayMetrics.density).toInt(); setPadding(p, p / 2, p, p)
        addTextChangedListener(object : TextWatcher {
            private var from = 0; private var to = 0
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { from = start; to = start + count }
            override fun afterTextChanged(e: Editable) { if (!loading) { paintLines(e, from, to); onEdit() } }
        })
    }

    fun load(t: String, s: Syntax, c: IntArray, editable: Boolean) {
        syntax = s; colors = c; loading = true
        if (!editable) { keyListener = null; setTextIsSelectable(true) }
        setText(t, BufferType.EDITABLE); if (t.length < 400_000) paint(text, 0, text.length)
        loading = false; setSelection(0)
    }

    private fun paintLines(e: Editable, from: Int, to: Int) {
        val a = e.lastIndexOf('\n', (from - 1).coerceAtLeast(0)).let { if (from == 0 || it < 0) 0 else it + 1 }
        val b = e.indexOf('\n', to.coerceAtMost(e.length)).let { if (it < 0) e.length else it }
        e.getSpans(a, b, ForegroundColorSpan::class.java).forEach { if (e.getSpanStart(it) >= a) e.removeSpan(it) }
        paint(e, a, b)
    }

    private fun paint(e: Editable, a: Int, b: Int) {
        if (syntax == Syntax.NONE) return
        for (m in syntax.rx.findAll(e.subSequence(a, b).toString())) {
            val c = m.groups; val i = when { c["s"] != null -> 0; c["c"] != null -> 1; c["k"] != null -> 2; else -> 3 }
            e.setSpan(ForegroundColorSpan(colors[i]), a + m.range.first, a + m.range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun find(q: String): Boolean {
        if (q.isEmpty()) return false
        val t = text; var i = t.indexOf(q, selectionEnd.coerceAtLeast(0), true); if (i < 0) i = t.indexOf(q, 0, true)
        if (i < 0) return false
        requestFocus(); setSelection(i, i + q.length); bringPointIntoView(i); return true
    }
}

class EditorState { internal var view: CodeView? = null; var dirty by mutableStateOf(false); val text get() = view?.text.toString() }

@Composable
fun CodeEditor(text: String, syntax: Syntax, editable: Boolean, state: EditorState, say: (String) -> Unit) = Column(Modifier.fillMaxSize()) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) intArrayOf(0xFF9BD08A.toInt(), 0xFF8A919C.toInt(), 0xFF8FB4FF.toInt(), 0xFFE0B56C.toInt()) else intArrayOf(0xFF1F7A3A.toInt(), 0xFF7A808A.toInt(), 0xFF1B3BD6.toInt(), 0xFF9A5B00.toInt())
    val fg = MaterialTheme.colorScheme.onSurface.toArgb()
    var q by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SearchField(q, "Buscar en el texto") { q = it } }
        IconButton({ if (state.view?.find(q) == false && q.isNotEmpty()) say("Sin coincidencias") }) { Icon(Icons.Default.KeyboardArrowDown, "Siguiente") }
        Spacer(Modifier.width(8.dp))
    }
    key(text) {
        AndroidView({ c -> CodeView(c).also { v -> v.load(text, syntax, colors, editable); v.onEdit = { state.dirty = true }; state.view = v; state.dirty = false } }, Modifier.fillMaxSize(), update = { it.setTextColor(fg) })
    }
}
