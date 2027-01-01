package com.upstack.ui

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.NonPhysicalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileListener
import com.intellij.openapi.vfs.VirtualFileSystem
import com.upstack.actions.PrTarget
import com.upstack.stack.OpenPullRequest
import java.beans.PropertyChangeListener
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.swing.Icon
import javax.swing.JComponent

/**
 * Opens the page of a pull request in its own editor tab, one per pull request. Opening one that is already open
 * focuses its tab instead of making another.
 */
internal object PullRequestEditors {

    private val FILES = Key.create<MutableMap<String, PullRequestVirtualFile>>("upstack.pullRequestFiles")
    private val EDITORS = Key.create<MutableMap<String, PullRequestFileEditor>>("upstack.pullRequestEditors")

    /** [tab] null: the one it is in, or the first. [path]: the file to show in the changes. */
    fun show(project: Project, pr: OpenPullRequest, target: PrTarget, tab: PageTab? = null, path: String? = null) {
        val files = files(project)
        val file = synchronized(files) {
            files.getOrPut(pr.url) { PullRequestVirtualFile(pr.url, pr.number) }
        }
        file.pr = pr
        file.target = target
        val editors = editors(project)
        val open = synchronized(editors) { editors[file.path] }
        if (open != null && open.isValid()) {
            focus(project, file)
            if (tab != null) open.show(tab, path)
            return
        }
        // Its editor may take a moment: it goes to that tab when it is made.
        file.asked = tab?.let { it to path }
        OpenFileDescriptor(project, file).navigate(true)
    }

    fun opened(project: Project, file: PullRequestVirtualFile, editor: PullRequestFileEditor) {
        val editors = editors(project)
        synchronized(editors) { editors[file.path] = editor }
    }

    fun closed(project: Project, file: PullRequestVirtualFile, editor: PullRequestFileEditor) {
        val editors = editors(project)
        synchronized(editors) { if (editors[file.path] === editor) editors.remove(file.path) }
    }

    private fun files(project: Project): MutableMap<String, PullRequestVirtualFile> =
        project.getUserData(FILES) ?: synchronized(project) {
            project.getUserData(FILES) ?: HashMap<String, PullRequestVirtualFile>().also { project.putUserData(FILES, it) }
        }

    private fun editors(project: Project): MutableMap<String, PullRequestFileEditor> =
        project.getUserData(EDITORS) ?: synchronized(project) {
            project.getUserData(EDITORS) ?: HashMap<String, PullRequestFileEditor>().also { project.putUserData(EDITORS, it) }
        }

    /**
     * FileEditorManager is Kotlin on 2026.3 and Java on 2026.2, so a direct call would compile to its Companion,
     * which 2026.2 does not have. Called through reflection, the public methods exist in both.
     */
    private fun focus(project: Project, file: VirtualFile) {
        val type = Class.forName("com.intellij.openapi.fileEditor.FileEditorManager")
        val manager = type.getMethod("getInstance", Project::class.java).invoke(null, project)
        val open = type.getMethod("isFileOpen", VirtualFile::class.java).invoke(manager, file) as Boolean
        if (open) {
            type.getMethod("openFile", VirtualFile::class.java, Boolean::class.javaPrimitiveType).invoke(manager, file, true)
        } else {
            // The test editor manager does not count custom editors as open files; selecting the editor focuses its tab.
            type.getMethod("setSelectedEditor", VirtualFile::class.java, String::class.java)
                .invoke(manager, file, PullRequestFileEditorProvider.EDITOR_TYPE_ID)
        }
    }
}

/** A pull request page seen by the editor as a file: its tab says its number and it cannot be written. */
internal class PullRequestVirtualFile(url: String, val number: Int) : VirtualFile() {
    @Volatile
    var pr: OpenPullRequest? = null

    @Volatile
    var target: PrTarget? = null

    @Volatile
    var asked: Pair<PageTab, String?>? = null

    private val address = url

    init {
        // The test editor manager picks the provider from the file; the real one reads the extension point.
        putUserData(FileEditorProvider.KEY, PullRequestFileEditorProvider())
    }

    override fun getName(): String = "#$number"

    override fun getFileSystem(): VirtualFileSystem = PullRequestFileSystem

    override fun getPath(): String = "/upstack/pull-request/$address"

    override fun getFileType(): FileType = PullRequestFileType

    override fun isWritable(): Boolean = false

    override fun isDirectory(): Boolean = false

    override fun isValid(): Boolean = true

    override fun getParent(): VirtualFile? = null

    override fun getChildren(): Array<VirtualFile>? = null

    override fun getOutputStream(requestor: Any?, newModificationStamp: Long, newTimeStamp: Long): OutputStream =
        throw IOException("A pull request page is read only")

    override fun contentsToByteArray(): ByteArray = ByteArray(0)

    override fun getTimeStamp(): Long = 0L

    override fun getLength(): Long = 0L

    override fun refresh(asynchronous: Boolean, recursive: Boolean, postRunnable: Runnable?) {}

    override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
}

internal object PullRequestFileSystem : VirtualFileSystem(), NonPhysicalFileSystem {
    override fun getProtocol(): String = "upstack"

    override fun findFileByPath(path: String): VirtualFile? = null

    override fun refresh(asynchronous: Boolean) {}

    override fun refreshAndFindFileByPath(path: String): VirtualFile? = null

    override fun addVirtualFileListener(listener: VirtualFileListener) {}

    override fun removeVirtualFileListener(listener: VirtualFileListener) {}

    override fun deleteFile(requestor: Any?, file: VirtualFile) {
        throw IOException("A pull request page is read only")
    }

    override fun moveFile(requestor: Any?, file: VirtualFile, newParent: VirtualFile) {
        throw IOException("A pull request page is read only")
    }

    override fun renameFile(requestor: Any?, file: VirtualFile, newName: String) {
        throw IOException("A pull request page is read only")
    }

    override fun createChildFile(requestor: Any?, parent: VirtualFile, name: String): VirtualFile {
        throw IOException("A pull request page is read only")
    }

    override fun createChildDirectory(requestor: Any?, parent: VirtualFile, name: String): VirtualFile {
        throw IOException("A pull request page is read only")
    }

    override fun copyFile(requestor: Any?, file: VirtualFile, newParent: VirtualFile, copyName: String): VirtualFile {
        throw IOException("A pull request page is read only")
    }

    override fun isReadOnly(): Boolean = true
}

internal object PullRequestFileType : FileType {
    override fun getName(): String = "UPSTACK_PULL_REQUEST"

    override fun getDescription(): String = "Pull request"

    override fun getDefaultExtension(): String = ""

    override fun getIcon(): Icon = IconLoader.getIcon("/icons/upstack.svg", PullRequestFileType::class.java)

    override fun isBinary(): Boolean = true
}

internal class PullRequestFileEditor(
    private val project: Project,
    private val file: PullRequestVirtualFile,
) : UserDataHolderBase(), FileEditor {
    private val panel = PullRequestDetailPanel(project, requireNotNull(file.pr), requireNotNull(file.target))
    private var disposed = false

    init {
        PullRequestEditors.opened(project, file, this)
        file.asked?.let { (tab, path) -> show(tab, path) }
        file.asked = null
    }

    fun show(tab: PageTab, path: String?) = panel.show(tab, path)

    override fun getComponent(): JComponent = panel

    override fun getPreferredFocusedComponent(): JComponent = panel

    override fun getFile(): VirtualFile = file

    override fun getName(): String = "#${file.number}"

    override fun getState(level: FileEditorStateLevel): FileEditorState = FileEditorState.NO_STATE

    override fun setState(state: FileEditorState) {}

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = !disposed

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

    override fun dispose() {
        if (disposed) return
        disposed = true
        PullRequestEditors.closed(project, file, this)
        Disposer.dispose(panel)
    }
}

internal class PullRequestFileEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean = file is PullRequestVirtualFile && file.pr != null && file.target != null

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = PullRequestFileEditor(project, file as PullRequestVirtualFile)

    override fun getEditorTypeId(): String = EDITOR_TYPE_ID

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

    internal companion object {
        const val EDITOR_TYPE_ID = "UpstackPullRequest"
    }
}
