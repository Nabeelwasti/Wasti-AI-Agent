package ai.wasti.nexus

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Narrow, opt-in Termux launcher. The intent always invokes the installed NEXUS
 * companion command with fixed arguments; user prompts and arbitrary shell strings
 * are never passed to Termux.
 */
internal object NexusTermuxBridge {
    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    private const val SERVICE_CLASS = "com.termux.app.RunCommandService"
    private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    private const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    private const val EXTRA_COMMAND_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(
            TERMUX_PACKAGE,
            PackageManager.PackageInfoFlags.of(0)
        )
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun canRunCommands(context: Context): Boolean =
        context.checkSelfPermission(RUN_COMMAND_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun startConfiguredServer(context: Context) {
        check(isInstalled(context)) {
            "Install the official Termux app first, then install the NEXUS companion script."
        }
        check(canRunCommands(context)) {
            "Termux auto-start is not authorized. Grant WASTI NEXUS the 'Run commands in Termux environment' permission in Android App Info, and enable allow-external-apps in Termux only if you trust this app."
        }
        val intent = Intent(ACTION_RUN_COMMAND).apply {
            component = ComponentName(TERMUX_PACKAGE, SERVICE_CLASS)
            putExtra(EXTRA_COMMAND_PATH, "\$PREFIX/bin/nexus")
            putExtra(EXTRA_ARGUMENTS, arrayOf("server", "start"))
            putExtra(EXTRA_WORKDIR, "~")
            putExtra(EXTRA_BACKGROUND, true)
            putExtra(EXTRA_COMMAND_LABEL, "Start WASTI NEXUS local inference")
            putExtra(
                EXTRA_COMMAND_DESCRIPTION,
                "Starts the preconfigured loopback-only llama.cpp server. No prompt or arbitrary command is passed."
            )
        }
        context.startService(intent)
    }
}
