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
        val result = runExternalPicker(
            DesktopFileDialogCommands.buildPowerShellDialogProcess(
                DesktopFileDialogCommands.WINDOWS_FOLDER_DIALOG_SCRIPT,
                envVars,
            ),
        )
        return resolveOutcome(result) { pickDirectorySwing(title, initialDir) }
    }

    private fun pickFileWindows(title: String, extensions: List<String>, initialDir: File?): File? {
        val envVars = buildMap {
            put("REVERA_DIALOG_TITLE", title)
            put("REVERA_DIALOG_FILTER", buildWindowsFileFilter(extensions))
            if (initialDir != null) put("REVERA_DIALOG_DIR", initialDir.absolutePath)
        }
        val result = runExternalPicker(
            DesktopFileDialogCommands.buildPowerShellDialogProcess(
                DesktopFileDialogCommands.WINDOWS_FILE_DIALOG_SCRIPT,
                envVars,
            ),
        )
        return resolveOutcome(result) {
            resolveOutcome(pickFileAwt(title, extensions, initialDir)) {
                pickFileSwing(title, extensions, initialDir)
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
        val outcome = runOnEdt(
            interruptedValue = DialogOutcome.Cancelled,
            failedValue = DialogOutcome.Unavailable,
        ) {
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
        return resolveOutcome(outcome) { pickDirectorySwing(title, initialDir) }
    }

    private fun pickFileMacOs(title: String, extensions: List<String>, initialDir: File?): File? =
        resolveOutcome(pickFileAwt(title, extensions, initialDir)) {
            pickFileSwing(title, extensions, initialDir)
        }

    private fun pickFileAwt(title: String, extensions: List<String>, initialDir: File?): DialogOutcome =
        runOnEdt(
            interruptedValue = DialogOutcome.Cancelled,
            failedValue = DialogOutcome.Unavailable,
        ) {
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

    private fun pickDirectorySwing(title: String, initialDir: File?): File? =
        runOnEdt(interruptedValue = null, failedValue = null) {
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
        runOnEdt(interruptedValue = null, failedValue = null) {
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

    private fun <T> runOnEdt(interruptedValue: T, failedValue: T, block: () -> T): T {
        if (EventQueue.isDispatchThread()) {
            return block()
        }
        var result: T = failedValue
        var failure: RuntimeException? = null
        try {
            EventQueue.invokeAndWait {
                try {
                    result = block()
                } catch (e: RuntimeException) {
                    failure = e
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return interruptedValue
        } catch (e: Exception) {
            logger?.warn(TAG, "File dialog execution failed on EDT", e)
            return failedValue
        }
        failure?.let { throw it }
        return result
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

    private fun resolveOutcome(outcome: DialogOutcome, onUnavailable: () -> File?): File? = when (outcome) {
        is DialogOutcome.Selected -> outcome.file
        DialogOutcome.Cancelled -> null
        DialogOutcome.Unavailable -> onUnavailable()
    }

    private sealed interface DialogOutcome {
        data class Selected(val file: File) : DialogOutcome
        data object Cancelled : DialogOutcome
        data object Unavailable : DialogOutcome
    }

    companion object {
        private const val TAG = "FileDialogs"
        private const val MACOS_DIR_DIALOG_PROP = "apple.awt.fileDialogForDirectories"

        fun normalizeExtensions(extensions: List<String>): List<String> =
            DesktopFileDialogCommands.normalizeExtensions(extensions)

        fun buildWindowsFileFilter(extensions: List<String>): String =
            DesktopFileDialogCommands.buildWindowsFileFilter(extensions)

        fun buildZenityFileFilter(extensions: List<String>): String? =
            DesktopFileDialogCommands.buildZenityFileFilter(extensions)

        fun buildKdialogFileFilter(extensions: List<String>): String =
            DesktopFileDialogCommands.buildKdialogFileFilter(extensions)

        fun buildRevealCommand(platform: DesktopPlatform, target: File): List<String>? =
            DesktopFileDialogCommands.buildRevealCommand(platform, target)

        fun findExecutableOnPath(name: String, pathEnv: String?): File? =
            DesktopFileDialogCommands.findExecutableOnPath(name, pathEnv)
    }
}
