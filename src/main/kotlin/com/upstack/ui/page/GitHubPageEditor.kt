package com.upstack.ui.page

import com.intellij.openapi.Disposable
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
import com.upstack.stack.OpenPullRequest
import com.upstack.stack.PrTarget
import com.upstack.stack.Subject
import com.upstack.ui.issues.IssueDetailPanel
import com.upstack.ui.pr.PageTab
import com.upstack.ui.pr.PullRequestDetailPanel
import com.upstack.ui.review.LayerChangesPanel
import git4idea.repo.GitRepository
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/** The editor tabs of the pages of GitHub, one for each page: opening one that is already open goes to its tab. */
internal object PageEditors {

    private val FILES = Key.create<MutableMap<String, GitHubPageFile>>("upstack.pageFiles")
    private val EDITORS = Key.create<MutableMap<String, GitHubPageEditor>>("upstack.pageEditors")

    /** The file of the page at [url], made the first time. */
    fun file(project: Project, url: String, make: () -> GitHubPageFile): GitHubPageFile {
        val files = files(project)
        return synchronized(files) { files.getOrPut(url, make) }
    }

    /** Goes to the tab of [file]; null when it has none. */
    fun goTo(project: Project, file: GitHubPageFile): GitHubPageEditor? {
        val editors = editors(project)
        return synchronized(editors) { editors[file.path] }?.takeIf { it.isValid() }?.also { focus(project, file) }
    }

    fun open(project: Project, file: GitHubPageFile) = OpenFileDescriptor(project, file).navigate(true)

    /** What the page at [url] is about is not there any more. */
    fun close(project: Project, url: String) {
        val files = files(project)
        val file = synchronized(files) { files.remove(url) } ?: return
        val type = Class.forName("com.intellij.openapi.fileEditor.FileEditorManager")
        type.getMethod("closeFile", VirtualFile::class.java).invoke(type.getMethod("getInstance", Project::class.java).invoke(null, project), file)
    }

    fun opened(project: Project, file: GitHubPageFile, editor: GitHubPageEditor) {
        val editors = editors(project)
        synchronized(editors) { editors[file.path] = editor }
    }

    fun closed(project: Project, file: GitHubPageFile, editor: GitHubPageEditor) {
        val editors = editors(project)
        synchronized(editors) { if (editors[file.path] === editor) editors.remove(file.path) }
    }

    private fun files(project: Project): MutableMap<String, GitHubPageFile> =
        project.getUserData(FILES) ?: synchronized(project) {
            project.getUserData(FILES) ?: HashMap<String, GitHubPageFile>().also { project.putUserData(FILES, it) }
        }

    private fun editors(project: Project): MutableMap<String, GitHubPageEditor> =
        project.getUserData(EDITORS) ?: synchronized(project) {
            project.getUserData(EDITORS) ?: HashMap<String, GitHubPageEditor>().also { project.putUserData(EDITORS, it) }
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
                .invoke(manager, file, GitHubPageEditorProvider.EDITOR_TYPE_ID)
        }
    }
}

internal object PullRequestEditors {
    /** [tab] null: the one it is in, or the first. [path]: the file to show in the changes. */
    fun show(project: Project, pr: OpenPullRequest, target: PrTarget, tab: PageTab? = null, path: String? = null) {
        val file = PageEditors.file(project, pr.url) { PullRequestFile(pr.url, pr.number) } as PullRequestFile
        file.pr = pr
        file.target = target
        val open = PageEditors.goTo(project, file)
        if (open != null) {
            if (tab != null) (open.page as PullRequestDetailPanel).show(tab, path)
            return
        }
        // Its editor may take a moment: it goes to that tab when it is made.
        file.asked = tab?.let { it to path }
        PageEditors.open(project, file)
    }
}

internal object IssueEditors {
    fun show(project: Project, issue: Subject) {
        val file = PageEditors.file(project, issue.url) { IssueFile(issue) }
        if (PageEditors.goTo(project, file) == null) PageEditors.open(project, file)
    }
}

internal class IssueFile(private val issue: Subject) : GitHubPageFile("issue", issue.url, "#${issue.number}") {
    override fun make(project: Project): GitHubPage = IssueDetailPanel(project, issue)
}

internal class PullRequestFile(url: String, number: Int) : GitHubPageFile("pull-request", url, "#$number") {
    @Volatile
    var pr: OpenPullRequest? = null

    @Volatile
    var target: PrTarget? = null

    @Volatile
    var asked: Pair<PageTab, String?>? = null

    override val isReady: Boolean get() = pr != null && target != null

    override fun make(project: Project): GitHubPage = PullRequestDetailPanel(project, requireNotNull(pr), requireNotNull(target)).also { page ->
        asked?.let { (tab, path) -> page.show(tab, path) }
        asked = null
    }
}

/** What the layer of a stack changes, read with git. */
internal object LayerEditors {
    fun show(project: Project, repository: GitRepository, layer: LayerChangesPanel.LocalLayer) {
        val address = "${repository.root.path}/${layer.parentRef}...${layer.ref}"
        val file = PageEditors.file(project, address) { LayerChangesFile(repository, address, layer) }
        if (PageEditors.goTo(project, file) == null) PageEditors.open(project, file)
    }
}

internal class LayerChangesFile(private val repository: GitRepository, address: String, private val layer: LayerChangesPanel.LocalLayer) :
    GitHubPageFile("layer", address, layer.branch.substringAfterLast('/')) {
    override fun make(project: Project): JComponent = LayerChangesPanel(project, repository, layer).let { view ->
        object : JPanel(BorderLayout()), Disposable {
            init { add(view.withButtons(), BorderLayout.CENTER) }
            override fun dispose() = Disposer.dispose(view)
        }
    }
}

/** A page seen by the editor as a file: its tab says its number, or the name of its branch, and it cannot be written. */
internal abstract class GitHubPageFile(private val kind: String, private val address: String, private val title: String) : VirtualFile() {
    /** What it shows is known. */
    open val isReady: Boolean get() = true

    /** It is disposed with its tab. */
    abstract fun make(project: Project): JComponent

    init {
        // The test editor manager picks the provider from the file; the real one reads the extension point.
        putUserData(FileEditorProvider.KEY, GitHubPageEditorProvider())
    }

    override fun getName(): String = title

    override fun getFileSystem(): VirtualFileSystem = GitHubPageFileSystem

    override fun getPath(): String = "/upstack/$kind/$address"

    override fun getFileType(): FileType = GitHubPageFileType

    override fun isWritable(): Boolean = false

    override fun isDirectory(): Boolean = false

    override fun isValid(): Boolean = true

    override fun getParent(): VirtualFile? = null

    override fun getChildren(): Array<VirtualFile>? = null

    override fun getOutputStream(requestor: Any?, newModificationStamp: Long, newTimeStamp: Long): OutputStream =
        throw IOException("A page of GitHub is read only")

    override fun contentsToByteArray(): ByteArray = ByteArray(0)

    override fun getTimeStamp(): Long = 0L

    override fun getLength(): Long = 0L

    override fun refresh(asynchronous: Boolean, recursive: Boolean, postRunnable: Runnable?) {}

    override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
}

internal object GitHubPageFileSystem : VirtualFileSystem(), NonPhysicalFileSystem {
    override fun getProtocol(): String = "upstack"

    override fun findFileByPath(path: String): VirtualFile? = null

    override fun refresh(asynchronous: Boolean) {}

    override fun refreshAndFindFileByPath(path: String): VirtualFile? = null

    override fun addVirtualFileListener(listener: VirtualFileListener) {}

    override fun removeVirtualFileListener(listener: VirtualFileListener) {}

    override fun deleteFile(requestor: Any?, file: VirtualFile) {
        throw IOException("A page of GitHub is read only")
    }

    override fun moveFile(requestor: Any?, file: VirtualFile, newParent: VirtualFile) {
        throw IOException("A page of GitHub is read only")
    }

    override fun renameFile(requestor: Any?, file: VirtualFile, newName: String) {
        throw IOException("A page of GitHub is read only")
    }

    override fun createChildFile(requestor: Any?, parent: VirtualFile, name: String): VirtualFile {
        throw IOException("A page of GitHub is read only")
    }

    override fun createChildDirectory(requestor: Any?, parent: VirtualFile, name: String): VirtualFile {
        throw IOException("A page of GitHub is read only")
    }

    override fun copyFile(requestor: Any?, file: VirtualFile, newParent: VirtualFile, copyName: String): VirtualFile {
        throw IOException("A page of GitHub is read only")
    }

    override fun isReadOnly(): Boolean = true
}

internal object GitHubPageFileType : FileType {
    override fun getName(): String = "UPSTACK_GITHUB_PAGE"

    override fun getDescription(): String = "GitHub page"

    override fun getDefaultExtension(): String = ""

    override fun getIcon(): Icon = IconLoader.getIcon("/icons/upstack.svg", GitHubPageFileType::class.java)

    override fun isBinary(): Boolean = true
}

internal class GitHubPageEditor(private val project: Project, private val file: GitHubPageFile) : UserDataHolderBase(), FileEditor {
    val page: JComponent = file.make(project)
    private var disposed = false

    init {
        PageEditors.opened(project, file, this)
    }

    override fun getComponent(): JComponent = page

    override fun getPreferredFocusedComponent(): JComponent = page

    override fun getFile(): VirtualFile = file

    override fun getName(): String = file.name

    override fun getState(level: FileEditorStateLevel): FileEditorState = FileEditorState.NO_STATE

    override fun setState(state: FileEditorState) {}

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = !disposed

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

    override fun dispose() {
        if (disposed) return
        disposed = true
        PageEditors.closed(project, file, this)
        (page as? Disposable)?.let(Disposer::dispose)
    }
}

internal class GitHubPageEditorProvider : FileEditorProvider, DumbAware {

    override fun accept(project: Project, file: VirtualFile): Boolean = file is GitHubPageFile && file.isReady

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = GitHubPageEditor(project, file as GitHubPageFile)

    override fun getEditorTypeId(): String = EDITOR_TYPE_ID

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

    internal companion object {
        const val EDITOR_TYPE_ID = "UpstackPullRequest"
    }
}
