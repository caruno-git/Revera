package com.music.spotui.data.preferences

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import com.music.spotui.di.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Separate fonts for artist and album page headings; font files live in private app storage. */
object HeaderFontPref {
    enum class Kind { ARTIST, ALBUM }
    val choices = listOf("default", "serif", "sans", "mono", "custom")
    private val prefs get() = Graph.app.getSharedPreferences("header-fonts", Context.MODE_PRIVATE)
    private fun file(c: Context, kind: Kind) = File(c.filesDir, "header-fonts/${kind.name}.font")
    private var selected by mutableStateOf(Kind.entries.associateWith { prefs.getString(it.name, "default") ?: "default" })
    private var custom by mutableStateOf(Kind.entries.mapNotNull { k ->
        file(Graph.app, k).takeIf { it.isFile }?.let { f -> runCatching { k to FontFamily(Typeface.createFromFile(f)) }.getOrNull() }
    }.toMap())

    fun choice(kind: Kind) = selected[kind] ?: "default"
    fun hasCustom(kind: Kind) = kind in custom
    fun family(kind: Kind): FontFamily? = when (choice(kind)) {
        "serif" -> FontFamily.Serif
        "sans" -> FontFamily.SansSerif
        "mono" -> FontFamily.Monospace
        "custom" -> custom[kind]
        else -> null
    }

    fun select(kind: Kind, choice: String) {
        require(choice in choices && (choice != "custom" || hasCustom(kind)))
        prefs.edit().putString(kind.name, choice).apply()
        selected = selected + (kind to choice)
    }

    /** Bounded copy and validation happen off the UI thread; a bad import keeps the previous font. */
    suspend fun install(c: Context, kind: Kind, uri: Uri): Boolean {
        val loaded = withContext(Dispatchers.IO) {
            val target = file(c, kind)
            val parentDir = target.parentFile ?: return@withContext null
            parentDir.mkdirs()
            val temp = runCatching { File.createTempFile("import-", ".font", parentDir) }.getOrNull() ?: return@withContext null
            try {
                val inputStream = c.contentResolver.openInputStream(uri) ?: return@withContext null
                inputStream.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 8 * 1024 * 1024)
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val magic = temp.inputStream().use { ByteArray(4).also { bytes -> require(it.read(bytes) == 4) }.toList() }
                require(magic in listOf(listOf<Byte>(0, 1, 0, 0), "OTTO".toByteArray().toList(), "ttcf".toByteArray().toList(), "true".toByteArray().toList()))
                val face = FontFamily(Typeface.createFromFile(temp))
                check(temp.renameTo(target))
                face
            } catch (_: Exception) {
                null
            } finally {
                temp.delete()
            }
        } ?: return false
        custom = custom + (kind to loaded)
        select(kind, "custom")
        return true
    }
}
