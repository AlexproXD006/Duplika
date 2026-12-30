package dev.duplika

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.io.File

sealed interface InstallEvent {
    data class Confirm(val intent: Intent) : InstallEvent
    data class Done(val pkg: String) : InstallEvent
    data class Failed(val pkg: String, val message: String) : InstallEvent
}

object Installer {
    val events = MutableSharedFlow<InstallEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun allowed(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()
    fun permissionIntent(ctx: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))

    fun install(ctx: Context, pkg: String, apks: List<File>) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg); setSize(apks.sumOf { it.length() })
        }
        val id = pi.createSession(params)
        try {
            pi.openSession(id).use { s ->
                for (f in apks) s.openWrite(f.name, 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
                val i = Intent(ctx, InstallReceiver::class.java).putExtra("pkg", pkg)
                // Mutable: el sistema añade el resultado. El intent es explícito, así que nadie más puede recibirlo.
                s.commit(PendingIntent.getBroadcast(ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
            }
        } catch (e: Throwable) { runCatching { pi.abandonSession(id) }; throw e }
    }

    fun uninstall(ctx: Context, pkg: String) = ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    internal fun explain(status: Int, raw: String?): String {
        val m = raw.orEmpty()
        val known = when {
            "UPDATE_INCOMPATIBLE" in m || status == PackageInstaller.STATUS_FAILURE_CONFLICT && "PROVIDER" !in m && "PERMISSION" !in m -> "Ya hay una app con ese identificador firmada con otra clave. Desinstálala antes o cambia el identificador."
            "CONFLICTING_PROVIDER" in m || "DUPLICATE_PERMISSION" in m -> "Choca con otra app instalada que declara el mismo proveedor o permiso."
            "MISSING_SPLIT" in m -> "Faltan partes de la app (splits)."
            "NO_MATCHING_ABIS" in m || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "La app no es compatible con este dispositivo."
            "DEPRECATED_SDK" in m -> "Android rechaza apps tan antiguas."
            "VERSION_DOWNGRADE" in m -> "Hay instalada una versión más nueva."
            "VERIFICATION" in m.uppercase() -> "La verificación de Android ha bloqueado la instalación. Revisa el Bloqueador automático de Samsung y la verificación de desarrolladores."
            status == PackageInstaller.STATUS_FAILURE_ABORTED -> "Instalación cancelada."
            status == PackageInstaller.STATUS_FAILURE_BLOCKED -> "Bloqueada por el dispositivo. Revisa Ajustes > Seguridad y privacidad > Bloqueador automático."
            status == PackageInstaller.STATUS_FAILURE_STORAGE -> "No hay espacio suficiente."
            else -> "No se pudo instalar."
        }
        return if (m.isBlank()) known else "$known\n\nDetalle: $m"
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pkg = intent.getStringExtra("pkg").orEmpty()
        val e = when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val i = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (i != null) InstallEvent.Confirm(i) else InstallEvent.Failed(pkg, "El sistema no permitió confirmar la instalación.")
            }
            PackageInstaller.STATUS_SUCCESS -> InstallEvent.Done(pkg)
            else -> InstallEvent.Failed(pkg, Installer.explain(st, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)))
        }
        Installer.events.tryEmit(e)
    }
}
