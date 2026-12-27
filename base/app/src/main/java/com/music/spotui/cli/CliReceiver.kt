package com.music.spotui.cli

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.myspoti.engine.BuildConfig
import com.music.spotui.data.api.UpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.io.File

/**
 * The command line's door (`adb shell am broadcast -a <package>.CLI -p <package> --es cmd ...
 * --es args64 ... --es req <id>`), see docs/cli.md and tools/myspoti-cli. Only the adb shell may
 * send it (DUMP), the manifest turns it on in debug and beta builds only, and it answers nothing
 * elsewhere. The reply goes to `<external files>/cli/<req>.json` and, cut, to logcat under [TAG].
 */
class CliReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!enabled) return
        val cmd = intent.getStringExtra("cmd").orEmpty()
        val req = CliReply.safeRequestId(intent.getStringExtra("req")) ?: "last"
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                val reply = try {
                    val parsedArgs = CliParser.args(intent.getStringExtra("args"), intent.getStringExtra("args64"))
                    val command = CliParser.parse(cmd, parsedArgs)
                    CliReply.ok(cmd, dispatch(app, command))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: CliError) {
                    CliReply.error(cmd, e.message.orEmpty())
                } catch (e: Exception) {
                    CliReply.error(cmd, CliMask.text(e.message ?: e.toString()))
                }
                writeReply(app, req, reply)
                Log.i(TAG, "$req $cmd ${reply.take(3500)}")
                // 1: the receiver answered (an absent or disabled one leaves 0), how tools/myspoti-cli tells them apart.
                pending.resultCode = 1
                pending.resultData = if (reply.length < 1000) reply else null
            } finally {
                pending.finish()
            }
        }
    }

    private fun writeReply(app: Context, req: String, reply: String) {
        try {
            val dir = File(app.getExternalFilesDir(null), "cli").apply { mkdirs() }
            val tmp = File(dir, "$req.json.tmp")
            val dest = File(dir, "$req.json")
            tmp.writeText(reply)
            if (!tmp.renameTo(dest)) {
                Log.w(TAG, "$req: failed to move reply into place")
            }
        } catch (e: Exception) {
            Log.w(TAG, "$req: reply not written: $e")
        }
    }

    private suspend fun dispatch(ctx: Context, c: CliCommand): JsonElement = when (c) {
        CliCommand.Status -> CliPlaybackCommands.status(ctx)
        CliCommand.ExtList -> CliExtensionCommands.list()
        is CliCommand.ExtInstall -> CliExtensionCommands.install(c)
        is CliCommand.ExtUninstall -> CliExtensionCommands.uninstall(c)
        is CliCommand.ExtEnable -> CliExtensionCommands.enable(c)
        is CliCommand.ExtSetting -> CliExtensionCommands.setSetting(c)
        is CliCommand.ExtPress -> CliExtensionCommands.pressSetting(c)
        is CliCommand.ExtCall -> CliExtensionCommands.callHook(c)
        is CliCommand.ExtLog -> CliExtensionCommands.log(c)
        is CliCommand.ExtWhy -> CliExtensionCommands.why(c)
        is CliCommand.ExtStorage -> CliExtensionCommands.storage(c)
        is CliCommand.Play -> CliPlaybackCommands.play(c)
        is CliCommand.AutoMixSet -> CliAutoMixCommands.set(c)
        is CliCommand.AutoMixSegue -> CliAutoMixCommands.segue(c)
        CliCommand.AutoMixStatus -> CliAutoMixCommands.status()
        is CliCommand.AutoMixSettings -> CliAutoMixCommands.settings(c)
        CliCommand.AutoMixNext -> CliAutoMixCommands.next()
        is CliCommand.AutoMixFiles -> CliAutoMixCommands.files(ctx, c)
        is CliCommand.AutoMixSeek -> CliAutoMixCommands.seek(c)
        is CliCommand.JamJoin -> CliPlaybackCommands.jamJoin(c)
        CliCommand.JamStatus -> CliPlaybackCommands.jamStatus()
        CliCommand.JamLeave -> CliPlaybackCommands.jamLeave()
        CliCommand.CatalogStatus -> CliPlaybackCommands.catalogStatus()
        is CliCommand.Search -> CliPlaybackCommands.search(ctx, c)
        CliCommand.CatalogUpdate -> CliPlaybackCommands.catalogUpdate()
        is CliCommand.CatalogSource -> CliPlaybackCommands.catalogSource(c)
        CliCommand.Pause -> CliPlaybackCommands.pause()
        CliCommand.Devices -> CliPlaybackCommands.devices()
        is CliCommand.Transfer -> CliPlaybackCommands.transfer(c)
        is CliCommand.Volume -> CliPlaybackCommands.volume(c)
        CliCommand.Resume -> CliPlaybackCommands.resume()
        CliCommand.Next -> CliPlaybackCommands.next()
        CliCommand.Previous -> CliPlaybackCommands.previous()
        is CliCommand.Nav -> CliPlaybackCommands.nav(ctx, c)
    }

    companion object {
        const val TAG = "MyspotiCli"

        /** The error of a command this build does not have (tools/myspoti-cli exits with 5 on it). */
        const val DISABLED = "disabled in this build"

        /** Debug and beta builds; the manifest leaves the receiver off in the others too. */
        val enabled: Boolean get() = BuildConfig.DEBUG || UpdateChecker.isBeta

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** `nav <route>`: the app's screen navigates there (App collects it). */
        val nav = MutableSharedFlow<String>(extraBufferCapacity = 1)
    }
}
