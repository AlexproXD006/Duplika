package dev.duplika

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.duplika.ui.Root
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm by viewModels<MainVm>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        setContent { Root(vm) }
        lifecycleScope.launch {
            // En segundo plano Android no deja abrir la confirmación; STARTED basta mientras hay un diálogo encima.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Installer.events.collect { if (it is InstallEvent.Confirm) runCatching { startActivity(it.intent) }.onFailure { e -> vm.say(vm.describe(e)) } }
            }
        }
        if (state == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); receive(intent) }
    override fun onResume() { super.onResume(); vm.refresh() }

    private fun receive(i: Intent) {
        @Suppress("DEPRECATION")
        val u: Uri? = when (i.action) { Intent.ACTION_VIEW -> i.data; Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM); else -> null }
        if (u != null && u.scheme == "content") vm.importUris(listOf(u))
    }
}
