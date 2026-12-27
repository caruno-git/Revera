/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.os

import app.revera.desktop.contracts.DesktopPlatform
import java.io.File
import java.util.Base64
import java.util.Locale

/**
 * Platform command builders, filter formatters, and PowerShell helper scripts for [DesktopFileDialogs].
 */
internal object DesktopFileDialogCommands {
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

    fun buildPowerShellDialogProcess(script: String, envVars: Map<String, String>): ProcessBuilder {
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
        return builder
    }

    val WINDOWS_FOLDER_DIALOG_SCRIPT: String = """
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

    val WINDOWS_FILE_DIALOG_SCRIPT: String = """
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
