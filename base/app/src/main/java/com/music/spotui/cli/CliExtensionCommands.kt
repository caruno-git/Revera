package com.music.spotui.cli

import app.myspoti.engine.BuildConfig
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.Setting
import com.music.spotui.di.LocalPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.Grants
import com.music.spotui.ui.components.detectedLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** Executes extension-management CLI commands for [CliReceiver]. */
internal object CliExtensionCommands {
    fun list(): JsonElement = JsonArray(
        ready().registry.value.extensions.map { e ->
            val m = Extensions.manifest(e.id)
            buildJsonObject {
                put("id", e.id)
                put("name", e.name)
                put("version", e.version)
                put("enabled", e.enabled)
                put("running", Extensions.isRunning(e.id))
                put("source", e.source)
                e.disabledReason?.let { put("disabledReason", it) }
                Extensions.errors.value[e.id]?.let { put("error", CliMask.text(it, secrets(e.id))) }
                // Its last status probe: live, inactive (skipped for audio and downloads) or unknown (still used).
                val st = Extensions.statusOf(e.id)
                put("inactive", st?.state == "inactive")
                put("status", st?.state ?: "not probed")
                st?.detail?.let { put("statusDetail", CliMask.text(it, secrets(e.id))) }
                put("actions", JsonArray(m?.actionSet()?.map { JsonPrimitive(it.key) }.orEmpty()))
                put("settings", CliMask.settings(m?.settings.orEmpty(), Extensions.settingValues(e.id)))
            }
        },
    )

    suspend fun install(c: CliCommand.ExtInstall): JsonElement {
        val f = File(c.path)
        if (!f.isFile) {
            throw CliError("ext.install: no file at ${c.path} (push it under the app's external files folder)")
        }
        val zip = withContext(Dispatchers.IO) { f.readBytes() }
        val p = runCatching { ExtensionPackage.read(zip) }
            .getOrElse { throw CliError("ext.install: not an extension package: ${it.message}") }
        val m = p.manifest
        val plan = ready().plan(p)
        Extensions.install(zip, p, Grants.keys(m), "file", Extensions.clashes(m), { true }, noticeAccepted = true)
        return buildJsonObject {
            put("id", m.id)
            put("version", m.version)
            put("plan", plan::class.simpleName)
            put("running", Extensions.isRunning(m.id))
            Extensions.errors.value[m.id]?.let { put("error", CliMask.text(it, secrets(m.id))) }
        }
    }

    suspend fun uninstall(c: CliCommand.ExtUninstall): JsonElement {
        installed(c.id)
        Extensions.uninstall(c.id)
        return JsonNull
    }

    suspend fun enable(c: CliCommand.ExtEnable): JsonElement {
        installed(c.id)
        val m = Extensions.manifest(c.id)
        Extensions.setEnabled(c.id, c.on, if (c.on && m != null) Extensions.clashes(m) else emptyList()).join()
        return buildJsonObject {
            put("enabled", Extensions.registry.value.find(c.id)?.enabled)
            put("running", Extensions.isRunning(c.id))
        }
    }

    fun setSetting(c: CliCommand.ExtSetting): JsonElement {
        val s = setting(c.id, c.key)
        if (s.type == "button") throw CliError("ext.setting: ${c.key} is a button, use ext.press")
        Extensions.setSetting(c.id, c.key, c.json)
        return JsonPrimitive(if (c.json == null) "reset" else "set")
    }

    fun pressSetting(c: CliCommand.ExtPress): JsonElement {
        if (setting(c.id, c.key).type != "button") throw CliError("ext.press: ${c.key} is not a button")
        Extensions.pressSetting(c.id, c.key)
        return JsonPrimitive("pressed")
    }

    suspend fun callHook(c: CliCommand.ExtCall): JsonElement {
        installed(c.id)
        val answer = try {
            Extensions.callHook(c.id, c.hook, c.input)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw CliError("ext.call: ${e.message ?: e}")
        }
        return answer?.let {
            CliMask.json(runCatching { Json.parseToJsonElement(it) }.getOrElse { _ -> JsonPrimitive(it) }, secrets(c.id))
        } ?: JsonNull
    }

    fun log(c: CliCommand.ExtLog): JsonElement {
        installed(c.id)
        val known = secrets(c.id)
        return JsonArray(Extensions.logLines(c.id).takeLast(c.lines).map { JsonPrimitive(CliMask.text(it, known)) })
    }

    suspend fun why(c: CliCommand.ExtWhy): JsonElement {
        // Debug builds only: a beta's receiver answers that it is off here (the CLI's exit code 5).
        if (!BuildConfig.DEBUG) throw CliError(CliReceiver.DISABLED)
        // The song playing now: what the decoder reports, read on the player's thread.
        withContext(Dispatchers.Main) {
            val t = LocalPlayer.current()?.uri?.takeIf { it.scheme == ExtensionAudio.SCHEME }
            val detected = detectedLabel(LocalPlayer.audioFormat())
            if (t != null && detected != null) {
                Extensions.noteAttempt(t.lastPathSegment) { it.copy(detected = detected) }
            }
        }
        val known = Extensions.registry.value.extensions.flatMap { secrets(it.id) }
        return CliMask.json(Extensions.attempts.toJson(c.n), known)
    }

    fun storage(c: CliCommand.ExtStorage): JsonElement {
        installed(c.id)
        val values = Extensions.storageValues(c.id)
        return buildJsonObject {
            put("keys", JsonArray(values.keys.sorted().map(::JsonPrimitive)))
            put("bytes", values.entries.sumOf { it.key.length + it.value.length })
        }
    }

    private fun ready(): Extensions =
        Extensions.also { if (!it.isReady) throw CliError("extensions are not loaded yet") }

    private fun installed(id: String) {
        if (ready().registry.value.find(id) == null) throw CliError("$id is not installed")
    }

    private fun setting(id: String, key: String): Setting {
        installed(id)
        return Extensions.manifest(id)?.settings?.firstOrNull { it.key == key }
            ?: throw CliError("$id has no setting '$key'")
    }

    private fun secrets(id: String): List<String> {
        val m = Extensions.manifest(id)
        return CliMask.knownSecrets(
            m?.settings.orEmpty(),
            Extensions.settingValues(id),
            Extensions.storageValues(id),
        )
    }
}
