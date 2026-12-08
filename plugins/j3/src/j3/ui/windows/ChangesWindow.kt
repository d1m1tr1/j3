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
    // Beside the title: which changes are listed, always as the select. At the right: the totals, then three icon buttons.
    val scope = ScopeAction(changes::scopeMenu, changes::scopeShownNow, changes::pickScope, changes::scopeTip, changes::scopeControl)
    changes.scopeSaid = scope::said
    val totals = TotalsAction({ changes.headerTotals }) { changes.headerTurning }
    // When the header is too narrow for the select whole, the totals give way. The select then says their words.
    scope.onTight = totals::hide
    scope.givenBack = totals::givenBack
    scope.totalsSaid = totals::words
    val read = HeaderIconAction(changes::readLook) { changes.refresh() }
    val review = HeaderIconAction(changes::reviewLook) { changes.askReview() }
    val more = HeaderIconAction(changes::moreLook) { changes.showMore(it) }
    changes.moreAnchor = more::anchor
    changes.onReview = {
      totals.refresh()
      review.refresh()
    }
    changes.pressReviewInHeader = review::pressDrawn
    changes.countSaid = totals::said
    changes.totalsSized = totals::sizeSaid
    changes.onFilled = {
      scope.refresh()
      totals.refresh()
      read.refresh()
      review.refresh()
      more.refresh()
    }
    (toolWindow as? ToolWindowEx)?.setTabActions(scope)
    toolWindow.setTitleActions(listOf(totals, read, review, more))
  }
}
