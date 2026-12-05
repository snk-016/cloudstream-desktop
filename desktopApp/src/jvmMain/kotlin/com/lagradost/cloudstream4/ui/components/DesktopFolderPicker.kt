// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.ui.components

import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Windows / Desktop native folder and file selection dialogs.
 * Opens on the Swing / AWT Event Dispatch Thread (EDT) with system look and feel.
 */
object DesktopFolderPicker {

    /**
     * Opens a directory picker dialog.
     * Returns the selected [File] directory, or null if the user cancelled.
     */
    fun pickFolder(initialDir: File? = null): File? {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        } catch (_: Exception) {}

        var chosen: File? = null

        val runnable = Runnable {
            val chooser = JFileChooser().apply {
                dialogTitle = "Select Downloads Folder"
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
                if (initialDir != null && initialDir.exists()) {
                    currentDirectory = initialDir
                    selectedFile = initialDir
                }
            }
            val result = chooser.showOpenDialog(null)
            if (result == JFileChooser.APPROVE_OPTION) {
                chosen = chooser.selectedFile
            }
        }

        if (SwingUtilities.isEventDispatchThread()) {
            runnable.run()
        } else {
            SwingUtilities.invokeAndWait(runnable)
        }

        return chosen
    }

    /**
     * Opens a file picker dialog.
     * Returns the selected [File], or null if the user cancelled.
     */
    fun pickFile(
        dialogTitle: String = "Select Backup File",
        extension: String? = null,
        allowedExtensions: List<String> = emptyList(),
        initialDir: File? = null
    ): File? {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        } catch (_: Exception) {}

        var chosen: File? = null

        val runnable = Runnable {
            val chooser = JFileChooser().apply {
                this.dialogTitle = dialogTitle
                fileSelectionMode = JFileChooser.FILES_ONLY
                if (allowedExtensions.isNotEmpty()) {
                    val desc = "CloudStream Backups (${allowedExtensions.joinToString(", ") { "*.$it" }})"
                    fileFilter = FileNameExtensionFilter(desc, *allowedExtensions.toTypedArray())
                } else if (extension != null) {
                    fileFilter = FileNameExtensionFilter("CloudStream Backup (*.$extension)", extension)
                }
                if (initialDir != null && initialDir.exists()) {
                    currentDirectory = initialDir
                }
            }
            val result = chooser.showOpenDialog(null)
            if (result == JFileChooser.APPROVE_OPTION) {
                chosen = chooser.selectedFile
            }
        }

        if (SwingUtilities.isEventDispatchThread()) {
            runnable.run()
        } else {
            SwingUtilities.invokeAndWait(runnable)
        }

        return chosen
    }
}
