package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.model.MessageNode

// ChatService publishes saved nodes before the persistence worker releases their previews.
// Match IDs (never text) so repeated phrases remain distinct during that handoff.
internal fun appendLiveTranscripts(saved: List<MessageNode>, drafts: List<MessageNode>): List<MessageNode> {
    if (drafts.isEmpty()) return saved
    val pending = drafts.filterNot { draft -> saved.any { it.id == draft.id } }
    return if (pending.isEmpty()) saved else saved + pending
}
