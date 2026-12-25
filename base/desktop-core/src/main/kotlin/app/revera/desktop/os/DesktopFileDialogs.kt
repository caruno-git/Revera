/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopLogger
import app.revera.desktop.contracts.DesktopPlatform
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.File
import java.io.FilenameFilter
import java.io.IOException
import java.util.Base64
import java.util.Locale
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

class DesktopFileDialogs(
    private val platform: DesktopPlatform = DesktopPlatformPaths.detectPlatform(),
    private val logger: DesktopLogger? = null,
    private val headless: Boolean = GraphicsEnvironment.isHeadless(),
    private val pathEnv: () -> String? = { System.getenv("PATH") },
) {

    fun pickDirectory(title: String, initialDir: File? = null): File? {
        if (headless) return null
        val safeTitle = title.ifBlank { "Select Folder" }
        val startDir = initialDir?.takeIf { it.isDirectory }
        return when (platform) {
            DesktopPlatform.WINDOWS -> pickDirectoryWindows(safeTitle, startDir)
            DesktopPlatform.LINUX -> pickDirectoryLinux(safeTitle, startDir)
            DesktopPlatform.MACOS -> pickDirectoryMacOs(safeTitle, startDir)
            DesktopPlatform.UNKNOWN -> pickDirectorySwing(safeTitle, startDir)
        }
    }

    fun pickFile(title: String, extensions: List<String>, initialDir: File? = null): File? {
        if (headless) return null
        val safeTitle = title.ifBlank { "Select File" }
        val normalized = normalizeExtensions(extensions)
        val startDir = initialDir?.takeIf { it.isDirectory }
        return when (platform) {
            DesktopPlatform.WINDOWS -> pickFileWindows(safeTitle, normalized, startDir)
            DesktopPlatform.LINUX -> pickFileLinux(safeTitle, normalized, startDir)
            DesktopPlatform.MACOS -> pickFileMacOs(safeTitle, normalized, startDir)
            DesktopPlatform.UNKNOWN -> pickFileSwing(safeTitle, normalized, startDir)
        }
    }

    fun revealInFileManager(path: File): Boolean {
        val target = path.absoluteFile
        if (!target.exists() && target.parentFile?.exists() != true) {
            return false
        }
        val nativeCommand = buildRevealCommand(platform, target)
        if (nativeCommand != null) {
            try {
                ProcessBuilder(nativeCommand).start()
                return true
            } catch (e: IOException) {
                logger?.warn(TAG, "Native file manager command failed for ${target.path}", e)
            } catch (e: SecurityException) {
                logger?.warn(TAG, "Security policy blocked file manager command", e)
            }
        }
        return openDirectoryWithAwtDesktop(target)
    }

    private fun pickDirectoryWindows(title: String, initialDir: File?): File? {
        val envVars = buildMap {
            put("REVERA_DIALOG_TITLE", title)
            if (initialDir != null) put("REVERA_DIALOG_DIR", initialDir.absolutePath)
        }
        val result = runPowerShellDialog(WINDOWS_FOLDER_DIALOG_SCRIPT, envVars)
        return when (result) {
            is DialogOutcome.Selected -> result.file
            DialogOutcome.Cancelled -> null
            DialogOutcome.Unavailable -> pickDirectorySwing(title, initialDir)
        }
    }

    private fun pickFileWindows(title: String, extensions: List<String>, initialDir: File?): File? {
        val envVars = buildMap {
            put("REVERA_DIALOG_TITLE", title)
            put("REVERA_DIALOG_FILTER", buildWindowsFileFilter(extensions))
            if (initialDir != null) put("REVERA_DIALOG_DIR", initialDir.absolutePath)
        }
        val result = runPowerShellDialog(WINDOWS_FILE_DIALOG_SCRIPT, envVars)
        return when (result) {
            is DialogOutcome.Selected -> result.file
            DialogOutcome.Cancelled -> null
            DialogOutcome.Unavailable -> when (val awt = pickFileAwt(title, extensions, initialDir)) {
                is DialogOutcome.Selected -> awt.file
                DialogOutcome.Cancelled -> null
                DialogOutcome.Unavailable -> pickFileSwing(title, extensions, initialDir)
            }
        }
    }

    private fun pickDirectoryLinux(title: String, initialDir: File?): File? {
        val envPath = pathEnv()
        val zenity = findExecutableOnPath("zenity", envPath)
        if (zenity != null) {
            val command = buildList {
                add(zenity.absolutePath)
                add("--file-selection")
                add("--directory")
                add("--title=$title")
                if (initialDir != null) {
                    add("--filename=${initialDir.absolutePath}${File.separator}")
                }
            }
            when (val outcome = runExternalPicker(command)) {
                is DialogOutcome.Selected -> return outcome.file
                DialogOutcome.Cancelled -> return null
                DialogOutcome.Unavailable -> logger?.debug(TAG, "zenity directory dialog failed; trying fallback")
            }
        }

        val kdialog = findExecutableOnPath("kdialog", envPath)
        if (kdialog != null) {
            val startPath = initialDir?.absolutePath ?: System.getProperty("user.home", ".")
            val command = listOf(
                kdialog.absolutePath,
                "--getexistingdirectory",
                startPath,
                "--title",
                title,
            )
            when (val outcome = runExternalPicker(command)) {
                is DialogOutcome.Selected -> return outcome.file
                DialogOutcome.Cancelled -> return null
                DialogOutcome.Unavailable -> logger?.debug(TAG, "kdialog directory dialog failed; using Swing")
            }
        }

        return pickDirectorySwing(title, initialDir)
    }

    private fun pickFileLinux(title: String, extensions: List<String>, initialDir: File?): File? {
        val envPath = pathEnv()
        val zenity = findExecutableOnPath("zenity", envPath)
        if (zenity != null) {
            val filter = buildZenityFileFilter(extensions)
            val command = buildList {
                add(zenity.absolutePath)
                add("--file-selection")
                add("--title=$title")
                if (initialDir != null) {
                    add("--filename=${initialDir.absolutePath}${File.separator}")
                }
                if (filter != null) {
                    add("--file-filter=$filter")
                }
            }
            when (val outcome = runExternalPicker(command)) {
                is DialogOutcome.Selected -> return outcome.file
                DialogOutcome.Cancelled -> return null
                DialogOutcome.Unavailable -> logger?.debug(TAG, "zenity file dialog failed; trying fallback")
            }
        }

        val kdialog = findExecutableOnPath("kdialog", envPath)
        if (kdialog != null) {
            val startPath = initialDir?.absolutePath ?: System.getProperty("user.home", ".")
            val command = listOf(
                kdialog.absolutePath,
                "--getopenfilename",
                startPath,
                buildKdialogFileFilter(extensions),
                "--title",
                title,
            )
            when (val outcome = runExternalPicker(command)) {
                is DialogOutcome.Selected -> return outcome.file
                DialogOutcome.Cancelled -> return null
                DialogOutcome.Unavailable -> logger?.debug(TAG, "kdialog file dialog failed; using Swing")
            }
        }

        return pickFileSwing(title, extensions, initialDir)
    }

    private fun pickDirectoryMacOs(title: String, initialDir: File?): File? {
        val outcome = runOnEdtForOutcome {
            val previousProp = System.getProperty(MACOS_DIR_DIALOG_PROP)
            System.setProperty(MACOS_DIR_DIALOG_PROP, "true")
            try {
                val parentFrame: Frame? = null
                val dialog = FileDialog(parentFrame, title, FileDialog.LOAD)
                if (initialDir != null) {
                    dialog.directory = initialDir.absolutePath
                }
                dialog.isVisible = true
                val chosenDir = dialog.directory
                val chosenFile = dialog.file
                dialog.dispose()
                if (chosenDir != null && chosenFile != null) {
                    DialogOutcome.Selected(File(chosenDir, chosenFile))
                } else {
                    DialogOutcome.Cancelled
                }
            } catch (e: Exception) {
                logger?.warn(TAG, "macOS native directory dialog failed; falling back to Swing", e)
                DialogOutcome.Unavailable
            } finally {
                if (previousProp == null) {
                    System.clearProperty(MACOS_DIR_DIALOG_PROP)
                } else {
                    System.setProperty(MACOS_DIR_DIALOG_PROP, previousProp)
                }
            }
        }
        return when (outcome) {
            is DialogOutcome.Selected -> outcome.file
            DialogOutcome.Cancelled -> null
            DialogOutcome.Unavailable -> pickDirectorySwing(title, initialDir)
        }
    }

    private fun pickFileMacOs(title: String, extensions: List<String>, initialDir: File?): File? =
        when (val outcome = pickFileAwt(title, extensions, initialDir)) {
            is DialogOutcome.Selected -> outcome.file
            DialogOutcome.Cancelled -> null
            DialogOutcome.Unavailable -> pickFileSwing(title, extensions, initialDir)
        }

    private fun pickFileAwt(title: String, extensions: List<String>, initialDir: File?): DialogOutcome {
        return runOnEdtForOutcome {
            try {
                val parentFrame: Frame? = null
                val dialog = FileDialog(parentFrame, title, FileDialog.LOAD)
                if (initialDir != null) {
                    dialog.directory = initialDir.absolutePath
                }
                if (extensions.isNotEmpty()) {
                    dialog.filenameFilter = FilenameFilter { _, name ->
                        val lower = name.lowercase(Locale.ROOT)
                        extensions.any { ext -> lower.endsWith(".$ext") }
                    }
                }
                dialog.isVisible = true
                val chosenDir = dialog.directory
                val chosenFile = dialog.file
                dialog.dispose()
                if (chosenDir != null && chosenFile != null) {
                    DialogOutcome.Selected(File(chosenDir, chosenFile))
                } else {
                    DialogOutcome.Cancelled
                }
            } catch (e: Exception) {
                logger?.warn(TAG, "AWT FileDialog failed", e)
                DialogOutcome.Unavailable
            }
        }
    }

    private fun pickDirectorySwing(title: String, initialDir: File?): File? = runOnEdtForFile {
        val chooser = JFileChooser(initialDir).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
        }
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile
        } else {
            null
        }
    }

    private fun pickFileSwing(title: String, extensions: List<String>, initialDir: File?): File? =
        runOnEdtForFile {
            val chooser = JFileChooser(initialDir).apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.FILES_ONLY
                if (extensions.isNotEmpty()) {
                    val label = extensions.joinToString(", ") { "*.$it" }
                    fileFilter = FileNameExtensionFilter("Supported ($label)", *extensions.toTypedArray())
                }
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                chooser.selectedFile
            } else {
                null
            }
        }

    private fun runOnEdtForOutcome(block: () -> DialogOutcome): DialogOutcome {
        if (EventQueue.isDispatchThread()) {
            return block()
        }
        var outcome: DialogOutcome = DialogOutcome.Unavailable
        var failure: RuntimeException? = null
        try {
            EventQueue.invokeAndWait {
                try {
                    outcome = block()
                } catch (e: RuntimeException) {
                    failure = e
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return DialogOutcome.Cancelled
        } catch (e: Exception) {
            logger?.warn(TAG, "File dialog execution failed on EDT", e)
            return DialogOutcome.Unavailable
        }
        failure?.let { throw it }
        return outcome
    }

    private fun runOnEdtForFile(block: () -> File?): File? {
        if (EventQueue.isDispatchThread()) {
            return block()
        }
        var selected: File? = null
        var failure: RuntimeException? = null
        try {
            EventQueue.invokeAndWait {
                try {
                    selected = block()
                } catch (e: RuntimeException) {
                    failure = e
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (e: Exception) {
            logger?.warn(TAG, "File dialog execution failed on EDT", e)
            return null
        }
        failure?.let { throw it }
        return selected
    }

    private fun runPowerShellDialog(script: String, envVars: Map<String, String>): DialogOutcome {
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val builder = ProcessBuilder(
            "powershell.exe",
            "-NoLogo",
            "-NoProfile",
            "-NonInteractive",
            "-STA",
            "-OutputFormat",
            "Text",
            "-EncodedCommand",
            encoded,
        )
        builder.environment().putAll(envVars)
        return runExternalPicker(builder)
    }

    private fun runExternalPicker(command: List<String>): DialogOutcome =
        runExternalPicker(ProcessBuilder(command))

    private fun runExternalPicker(builder: ProcessBuilder): DialogOutcome {
        return try {
            val process = builder
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
            val exitCode = process.waitFor()
            when {
                exitCode == 0 && output.isNotEmpty() -> DialogOutcome.Selected(File(output))
                exitCode == 0 || exitCode == 1 -> DialogOutcome.Cancelled
                else -> DialogOutcome.Unavailable
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            DialogOutcome.Cancelled
        } catch (e: IOException) {
            logger?.debug(TAG, "External file dialog unavailable: ${e.message}")
            DialogOutcome.Unavailable
        } catch (e: SecurityException) {
            logger?.warn(TAG, "Security policy blocked external file dialog", e)
            DialogOutcome.Unavailable
        }
    }

    private fun openDirectoryWithAwtDesktop(target: File): Boolean {
        if (headless || !Desktop.isDesktopSupported()) return false
        val desktop = Desktop.getDesktop()
        if (!desktop.isSupported(Desktop.Action.OPEN)) return false
        val dir = if (target.isDirectory) target else (target.parentFile ?: target)
        if (!dir.exists()) return false
        return try {
            desktop.open(dir)
            true
        } catch (e: IOException) {
            logger?.warn(TAG, "AWT Desktop.open failed for ${dir.path}", e)
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private sealed interface DialogOutcome {
        data class Selected(val file: File) : DialogOutcome
        data object Cancelled : DialogOutcome
        data object Unavailable : DialogOutcome
    }

    companion object {
        private const val TAG = "FileDialogs"
        private const val MACOS_DIR_DIALOG_PROP = "apple.awt.fileDialogForDirectories"

        fun normalizeExtensions(extensions: List<String>): List<String> = extensions
            .map { it.trim().removePrefix("*.").removePrefix(".").lowercase(Locale.ROOT) }
            .filter { ext -> ext.isNotEmpty() && ext.all { ch -> ch.isLetterOrDigit() } }
            .distinct()

        fun buildWindowsFileFilter(extensions: List<String>): String {
            val normalized = normalizeExtensions(extensions)
            if (normalized.isEmpty()) return "All Files (*.*)|*.*"
            val pattern = normalized.joinToString(";") { "*.$it" }
            return "Supported Files ($pattern)|$pattern|All Files (*.*)|*.*"
        }

        fun buildZenityFileFilter(extensions: List<String>): String? {
            val normalized = normalizeExtensions(extensions)
            if (normalized.isEmpty()) return null
            val patterns = normalized.joinToString(" ") { "*.$it" }
            return "Supported Files | $patterns"
        }

        fun buildKdialogFileFilter(extensions: List<String>): String {
            val normalized = normalizeExtensions(extensions)
            if (normalized.isEmpty()) return "*"
            return normalized.joinToString(" ") { "*.$it" }
        }

        fun buildRevealCommand(platform: DesktopPlatform, target: File): List<String>? {
            val abs = target.absoluteFile
            return when (platform) {
                DesktopPlatform.WINDOWS -> {
                    if (abs.isFile) {
                        listOf("explorer.exe", "/select,${abs.absolutePath}")
                    } else {
                        val dir = if (abs.isDirectory) abs else (abs.parentFile ?: abs)
                        listOf("explorer.exe", dir.absolutePath)
                    }
                }
                DesktopPlatform.MACOS -> {
                    if (abs.isFile) {
                        listOf("open", "-R", abs.absolutePath)
                    } else {
                        val dir = if (abs.isDirectory) abs else (abs.parentFile ?: abs)
                        listOf("open", dir.absolutePath)
                    }
                }
                DesktopPlatform.LINUX -> {
                    val dir = if (abs.isDirectory) abs else (abs.parentFile ?: abs)
                    listOf("xdg-open", dir.absolutePath)
                }
                DesktopPlatform.UNKNOWN -> null
            }
        }

        fun findExecutableOnPath(name: String, pathEnv: String?): File? {
            if (name.isBlank() || pathEnv.isNullOrBlank()) return null
            for (dirPath in pathEnv.split(File.pathSeparatorChar)) {
                val trimmed = dirPath.trim()
                if (trimmed.isEmpty()) continue
                val candidate = File(trimmed, name)
                if (candidate.isFile && candidate.canExecute()) {
                    return candidate
                }
            }
            return null
        }

        private val WINDOWS_FOLDER_DIALOG_SCRIPT = """
            ${'$'}ProgressPreference = 'SilentlyContinue'
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            Add-Type -AssemblyName System.Windows.Forms
            ${'$'}dialog = New-Object System.Windows.Forms.FolderBrowserDialog
            ${'$'}dialog.Description = ${'$'}env:REVERA_DIALOG_TITLE
            ${'$'}dialog.ShowNewFolderButton = ${'$'}true
            if (${'$'}env:REVERA_DIALOG_DIR -and (Test-Path -LiteralPath ${'$'}env:REVERA_DIALOG_DIR)) {
                ${'$'}dialog.SelectedPath = ${'$'}env:REVERA_DIALOG_DIR
            }
            ${'$'}owner = New-Object System.Windows.Forms.Form
            ${'$'}owner.TopMost = ${'$'}true
            ${'$'}result = ${'$'}dialog.ShowDialog(${'$'}owner)
            ${'$'}owner.Dispose()
            if (${'$'}result -eq [System.Windows.Forms.DialogResult]::OK -and ${'$'}dialog.SelectedPath) {
                [Console]::Out.WriteLine(${'$'}dialog.SelectedPath)
                exit 0
            }
            exit 1
        """.trimIndent()

        private val WINDOWS_FILE_DIALOG_SCRIPT = """
            ${'$'}ProgressPreference = 'SilentlyContinue'
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            Add-Type -AssemblyName System.Windows.Forms
            ${'$'}dialog = New-Object System.Windows.Forms.OpenFileDialog
            ${'$'}dialog.Title = ${'$'}env:REVERA_DIALOG_TITLE
            ${'$'}dialog.Filter = ${'$'}env:REVERA_DIALOG_FILTER
            ${'$'}dialog.CheckFileExists = ${'$'}true
            ${'$'}dialog.Multiselect = ${'$'}false
            if (${'$'}env:REVERA_DIALOG_DIR -and (Test-Path -LiteralPath ${'$'}env:REVERA_DIALOG_DIR)) {
                ${'$'}dialog.InitialDirectory = ${'$'}env:REVERA_DIALOG_DIR
            }
            ${'$'}owner = New-Object System.Windows.Forms.Form
            ${'$'}owner.TopMost = ${'$'}true
            ${'$'}result = ${'$'}dialog.ShowDialog(${'$'}owner)
            ${'$'}owner.Dispose()
            if (${'$'}result -eq [System.Windows.Forms.DialogResult]::OK -and ${'$'}dialog.FileName) {
                [Console]::Out.WriteLine(${'$'}dialog.FileName)
                exit 0
            }
            exit 1
        """.trimIndent()
    }
}
