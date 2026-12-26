package j3.ui.files

import com.intellij.icons.AllIcons
import com.intellij.ide.FileIconProvider
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import j3.sessions.ThreadSessions
import j3.ui.chat.ComposerRequests
import j3.ui.chat.mention
import j3.ui.windows.J3Icons
import j3.workspace.J3Workspace
import java.awt.datatransfer.StringSelection
import javax.swing.Icon

/** The file of the tab an action of the tab row is for: a file on disk, in the j3 window. */
internal fun tabFile(e: AnActionEvent): VirtualFile? {
  val project = e.project ?: return null
  if (!J3Workspace.isWorkspace(project)) return null
  val file = e.getData(PlatformCoreDataKeys.FILE_EDITOR)?.file ?: e.getData(CommonDataKeys.VIRTUAL_FILE) ?: FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
  return file?.takeIf { it.isInLocalFileSystem && !it.isDirectory }
}

/** Whom [file] belongs to now: the thread it was opened for, or the one thread whose folder holds it. Reads what is kept in memory. */
internal fun ownerNow(file: VirtualFile): Owner? = ownerOf(file.path, file.getUserData(OWNER), ThreadSessions.getInstance().store.list())

/**
 * Puts a mention of the tab's file into the draft of the message of its thread, and brings that thread's
 * conversation to the front with the caret in the box. Nothing is sent. Disabled for a file of no thread: the
 * words under the pointer say why.
 */
internal class AddFileToMessageAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val file = tabFile(e)
    e.presentation.icon = J3Icons.AddToMessage
    e.presentation.isVisible = file != null
    val can = file?.let { addFileToMessage(it.path, ownerNow(it)) }
    e.presentation.isEnabled = can is AddToMessage.Ok
    e.presentation.description = (can as? AddToMessage.No)?.reason ?: "Put this file's path into the message of its thread"
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = tabFile(e) ?: return
    val can = addFileToMessage(file.path, ownerNow(file)) as? AddToMessage.Ok ?: return
    addToThread(project, can.threadId, can.relative)
  }
}

/** Leaves the mention of [relative] for the box of [threadId] and brings its conversation to the front. Nothing is sent. */
internal fun addToThread(project: Project, threadId: String, relative: String) {
  // Left for the box first: the box of a tab that is not on screen is drawn only when the tab is in front.
  ComposerRequests.insertWhenShown(threadId, mention(relative))
  project.service<j3.ui.ThreadsController>().actions.open(threadId)
}

/** "Tab options" at the right of the tab row: what else can be done with the file of the tab. */
internal class TabOptionsGroup : DefaultActionGroup() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.icon = AllIcons.Actions.More
    e.presentation.isPopupGroup = true
    e.presentation.isVisible = tabFile(e) != null
  }
}

/** Makes the file of the tab editable: this file alone, until its last tab closes. */
internal class EditFileAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    val file = tabFile(e)
    e.presentation.isVisible = file != null
    val locked = project != null && file != null && UnlockedFiles.of(project).locked(file)
    e.presentation.isEnabled = locked
    e.presentation.description = if (file != null && !locked) "This file can be edited already" else "Let this tab change the file"
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = tabFile(e) ?: return
    UnlockedFiles.of(project).unlock(file)
    val editor = e.getData(PlatformCoreDataKeys.FILE_EDITOR) ?: FileEditorManager.getInstance(project).selectedEditor
    if (editor is DiagramTextEditor && editor.file == file) editor.revealSource()
  }
}

/** Copies the whole path of the tab's file. */
internal class CopyFilePathAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = tabFile(e) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val file = tabFile(e) ?: return
    CopyPasteManager.getInstance().setContents(StringSelection(j3.shownFullPath(file.path)))
  }
}

/** The icon of a file in the j3 window is the picture of its type: a tab's title and the tree of Files draw the same one. */
internal class FilePictureProvider : FileIconProvider {
  override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? {
    if (project == null || file.isDirectory || !file.isInLocalFileSystem || !J3Workspace.isWorkspace(project)) return null
    return FilePictures.of(file.name)
  }
}

/** The actions that rewrite a file and ask only the disk whether they may: other line ends, and the mark at the start of a file. */
internal val CONVERTERS = listOf("ConvertToWindowsLineSeparators", "ConvertToUnixLineSeparators", "ConvertToMacLineSeparators", "AddBom", "RemoveBom")

/**
 * The platform's actions that rewrite a file with other line ends ask only whether the disk lets them. In the j3
 * window they are also held back for a file that is only read: each is wrapped once. Other projects are left alone.
 */
internal fun guardConverters() {
  val actions = com.intellij.openapi.actionSystem.ActionManager.getInstance()
  for (id in CONVERTERS) {
    val action = actions.getAction(id) ?: continue
    if (action !is LockedGuard) actions.replaceAction(id, LockedGuard(action))
  }
}

private class LockedGuard(delegate: com.intellij.openapi.actionSystem.AnAction) : com.intellij.openapi.actionSystem.AnActionWrapper(delegate) {
  /** Whether the action would rewrite a file of the j3 window that is only read, or a whole folder of them. */
  private fun held(e: AnActionEvent): Boolean {
    val project = e.project ?: return false
    if (!J3Workspace.isWorkspace(project)) return false
    val files = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.toList() ?: listOfNotNull(e.getData(CommonDataKeys.VIRTUAL_FILE))
    return files.any { it.isDirectory || UnlockedFiles.of(project).locked(it) }
  }

  override fun update(e: AnActionEvent) {
    super.update(e)
    if (held(e)) {
      e.presentation.isEnabled = false
      e.presentation.description = "This file is open to be read. Choose Edit File in the tab's options to change it."
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    if (!held(e)) super.actionPerformed(e)
  }
}

/** What is at the right of the tab row of a file: Add file to message, then Tab options. */
internal fun fileTabActions(): com.intellij.openapi.actionSystem.ActionGroup? =
  com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("j3.FileTab") as? com.intellij.openapi.actionSystem.ActionGroup

/** Leave files with a dedicated editor out of the ordinary text provider. */
internal fun plainTextEditorName(name: String): Boolean =
  !isMarkdown(name) && !isPictureName(name) && !isPdfName(name) && diagramFileKind(name) == null

/** A text file on disk in the j3 window, with j3's actions at the right of the tab row. */
internal class J3TextEditorProvider : com.intellij.openapi.fileEditor.FileEditorProvider, com.intellij.openapi.project.DumbAware {
  private val text get() = com.intellij.openapi.fileEditor.impl.text.TextEditorProvider.getInstance()

  override fun accept(project: Project, file: VirtualFile): Boolean =
    file.isInLocalFileSystem && !file.isDirectory && plainTextEditorName(file.name) &&
    J3Workspace.isWorkspace(project) && text.accept(project, file)

  override fun createEditor(project: Project, file: VirtualFile): com.intellij.openapi.fileEditor.FileEditor =
    J3TextEditor(text.createEditor(project, file) as com.intellij.openapi.fileEditor.TextEditor)

  override fun getEditorTypeId(): String = "J3TextEditor"
  override fun getPolicy(): com.intellij.openapi.fileEditor.FileEditorPolicy = com.intellij.openapi.fileEditor.FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private class J3TextEditor(private val source: com.intellij.openapi.fileEditor.TextEditor) : com.intellij.openapi.fileEditor.TextEditor by source {
  override fun getTabActions(): com.intellij.openapi.actionSystem.ActionGroup? = fileTabActions()
  override fun getFile(): VirtualFile? = source.file
  override fun getBackgroundHighlighter() = source.backgroundHighlighter
  override fun getCurrentLocation() = source.currentLocation
  override fun getStructureViewBuilder() = source.structureViewBuilder

  // What the platform's editor made is ended with it, as when the platform holds that editor itself.
  override fun dispose() = com.intellij.openapi.util.Disposer.dispose(source)
}
