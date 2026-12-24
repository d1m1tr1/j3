// Modified by j3.
package com.intellij.idea.customization.base

import com.intellij.platform.ide.customization.FeedbackReporter
import com.intellij.util.Url

/**
 * j3 has no pages on the web: no help, no list of keys, no page of the product, of downloads or of news, and no
 * place to send a report or a question to. Every address is null, so the platform shows no entry that would open
 * a page of JetBrains or of Rebased. The class keeps its base: the platform's update code casts to it.
 */
internal class RebasedExternalResourceUrls : IntelliJIdeaExternalResourceUrls() {
  override val basePatchDownloadUrl: Url
    get() {
      throw NotImplementedError()
    }

  // j3: not nullable in the base class, and asked for by the update code only, which j3 turns off
  override val productPageUrl: Url
    get() = error("j3 has no product page")

  override val helpPageUrl: ((topicId: String) -> Url)?
    get() = null

  override val keyboardShortcutsPdfUrl: Url?
    get() = null

  override val downloadPageUrl: Url?
    get() = null

  // j3: internal errors must not be filed against the Rebased project
  override val bugReportUrl: ((String) -> Url)?
    get() = null

  override val technicalSupportUrl: ((description: String) -> Url)?
    get() = null

  override val feedbackReporter: FeedbackReporter?
    get() = null

  override val youtrackProjectId: String
    get() {
      throw NotImplementedError()
    }

  override val shortProductNameUsedInForms
    get() = null

  override val useInIdeGeneralFeedback: Boolean
    get() = false

  override val useInIdeEvaluationFeedback: Boolean
    get() = false

  override val youTubeChannelUrl
    get() = null

  override val gettingStartedPageUrl
    get() = null

  override val whatIsNewPageUrl: Url?
    get() = null
}
