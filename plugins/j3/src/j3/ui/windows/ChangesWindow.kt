package j3.ui.windows

import com.intellij.openapi.components.service
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.ui.panel.ThreadPanelController
import j3.ui.right.ChangesTab
import j3.ui.right.ChangesTabActions
import j3.workspace.J3Workspace

/** The Changes window, on the right stripe: what the thread in front changed. */
internal class ChangesWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val controller = project.service<ThreadPanelController>()
    val changes = ChangesTab(
      project, controller.state, controller.right, controller.refreshing,
      ChangesTabActions(
        openCommitWindow = controller.actions.commit, refresh = controller::refresh, gitLog = controller.actions.gitLog,
        commit = { id, selection, andPush, root -> controller.commit(id, selection, andPush, root) }, stopCommit = controller::stopCommit, draftCommit = { id, draft, root -> controller.draftCommit(id, draft, root) },
        askMerge = { id, base -> controller.askMerge(id, base) }, stopMerge = controller::stopMerge, settle = controller::settleAfterMerge,
        askPush = { id, root -> controller.askPush(id, root) }, confirmPush = { id, shown -> controller.confirmPush(id, shown) }, dismissPush = controller::dismissPush,
        browse = { com.intellij.ide.BrowserUtil.browse(it) },
        setViewed = controller::setViewed,
        ship = { id, selection -> project.service<j3.ui.right.ShipController>().open(id, selection) },
        selectionShown = { id, selection -> project.service<j3.ui.right.ShipController>().shown(id, selection) },
        openDiff = controller::openDiffTab,
        generate = { id, selection, root -> controller.generate(id, selection, root) }, useGenerated = controller::useGenerated, fillGenerated = { id, root, paths -> controller.fillGenerated(id, root, paths) },
        reviewButton = { id, files, words, scope -> controller.reviewButton(id, files, words, scope) }, review = { id, scope, base, files, words -> controller.review(id, scope, base, files, words) }, dismissGenerated = controller::dismissGenerated,
      ),
      pushes = controller.pushes.states, commits = controller.commits.states, amends = controller.amends, merges = controller.merges.states,
      generates = controller.generates, agentReady = controller::generateReady,
    )
    val content = toolWindow.contentManager.factory.createContent(changes, "", false)
    // The panel ends with its content, also when the content goes before the tool window does.
    content.setDisposer(changes)
    content.isCloseable = false
    toolWindow.contentManager.addContent(content)
    // Beside the title: which changes are listed. At the right: read the folder again, and how the files are listed.
    val scope = ScopeAction(changes::scopeMenu, changes::scopeShownNow, changes::pickScope, changes::scopeTip, changes::scopeControl)
    changes.scopeSaid = scope::said
    // Review at the right of the scope, first of the header's buttons, as the board `ReviewButton` draws it.
    val review = ReviewAction(changes::reviewShown, changes::askReview)
    // The count of files before Review, as the board draws it.
    val count = FilesCountAction({ changes.headerFilesText }) { changes.headerTurning }
    changes.onReview = {
      count.refresh()
      review.refresh()
    }
    changes.pressReviewInHeader = review::pressDrawn
    changes.countSaid = count::said
    changes.onFilled = {
      scope.refresh()
      count.refresh()
      review.refresh()
    }
    (toolWindow as? ToolWindowEx)?.setTabActions(scope)
    val manager = com.intellij.openapi.actionSystem.ActionManager.getInstance()
    toolWindow.setTitleActions(listOf(count, review) + j3.ui.right.CHANGES_HEADER_IDS.mapNotNull { manager.getAction(it) })
    // In a narrow window the four icons are entries of the menu of the window instead: the scope is never cut.
    toolWindow.setAdditionalGearActions(com.intellij.openapi.actionSystem.DefaultActionGroup(j3.ui.right.CHANGES_HEADER_IDS.map { j3.ui.right.ChangesMenuAction(it) }))
  }
}
