package me.rerere.rikkahub.data.model

import android.net.Uri
import androidx.core.net.toUri
import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.InterruptedGenerationReason
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.InstantSerializer
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import java.time.Instant
import kotlin.uuid.Uuid

private const val CHAT_UPLOAD_SEGMENT = "/upload/"

// 会话专属上传目录段：filesDir/chat_uploads/<会话ID>/…，与旧的 /upload/ 一并纳入托管文件识别
private const val CHAT_UPLOADS_SEGMENT = "/chat_uploads/"

internal fun collectChatUploadFileUrls(messageNodes: List<MessageNode>): List<String> {
    return messageNodes
        .asSequence()
        .flatMap { node -> node.messages.asSequence() }
        .flatMap { message -> message.parts.asSequence() }
        .flatMap { part ->
            when (part) {
                is UIMessagePart.Image -> sequenceOf(part.url)
                is UIMessagePart.Document -> sequenceOf(part.url)
                is UIMessagePart.Video -> sequenceOf(part.url)
                is UIMessagePart.Audio -> sequenceOf(part.url)
                is UIMessagePart.ToolResult -> part.images.asSequence().map { it.url }
                else -> emptySequence()
            }
        }
        .filter { url ->
            url.startsWith("file://") &&
                (url.contains(CHAT_UPLOAD_SEGMENT) || url.contains(CHAT_UPLOADS_SEGMENT))
        }
        .toList()
}

/**
 * 精简版的会话信息，用于列表显示，不包含消息内容以避免 OOM
 */
data class ConversationSummary(
    val id: Uuid,
    val assistantId: Uuid,
    val title: String,
    val isPinned: Boolean = false,
    val createAt: Instant,
    val updateAt: Instant,
    val isConsolidated: Boolean = false,
    val rootId: Uuid = id,
    val branchNumber: Int? = null,
    val projectId: Uuid? = null,
)

@Serializable
enum class SessionMemoryPlacement {
    SYSTEM_PROMPT_AFTER,
    BEFORE_LATEST_MESSAGE;

    companion object {
        fun fromToolValue(value: String?): SessionMemoryPlacement {
            return when (value?.trim()?.lowercase()) {
                "system_prompt_after", "after_system_prompt", "system-prompt-after",
                "after-system-prompt", "system", "stable" -> SYSTEM_PROMPT_AFTER
                "before_latest_message", "before_latest_user_message", "before-latest-message",
                "before-latest-user-message", "latest", "dynamic" -> BEFORE_LATEST_MESSAGE
                else -> BEFORE_LATEST_MESSAGE
            }
        }
    }
}

@Serializable
data class SessionMemory(
    val id: Int,
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val placement: SessionMemoryPlacement = SessionMemoryPlacement.BEFORE_LATEST_MESSAGE,
)

@Serializable
data class Conversation(
    val id: Uuid = Uuid.Companion.random(),
    val assistantId: Uuid,
    val title: String = "",
    val messageNodes: List<MessageNode>,
    val truncateIndex: Int = -1,
    val chatSuggestions: List<String> = emptyList(),
    val isPinned: Boolean = false,
    val enabledModeIds: Set<Uuid> = emptySet(), // Per-chat enabled modes
    val explicitSkillContexts: Set<String> = emptySet(), // Per-chat Skill.md files injected directly (by skill name)
    // 分支计数：rootId 指向所属分支树的根会话 id（根会话/普通会话 = 自己）；branchNumber 为树内编号（根会话 = null）。
    val rootId: Uuid = id,
    val branchNumber: Int? = null,
    @Serializable(with = InstantSerializer::class)
    val createAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class)
    val updateAt: Instant = Instant.now(),
    val isConsolidated: Boolean = false,
    val contextSummary: String? = null, // Summary of pruned messages
    val contextSummaryUpToIndex: Int = -1, // Messages 0..N were summarized into contextSummary
    val lastPruneTime: Long = 0L, // Timestamp of last auto-prune
    val lastPruneMessageCount: Int = 0, // Messages pruned in last auto-prune
    val lastRefreshTime: Long = 0L, // Timestamp of last manual refresh
    val contextSummaryBoundaries: List<Int> = emptyList(), // History of summary boundary indices
    val contextSummaryPendingBoundaryIndex: Int = -1, // In-memory marker for active context compression divider
    val sessionMemories: List<SessionMemory> = emptyList(), // Memories that only apply to this conversation
    val workspaceOverrideId: String? = null, // 会话级工作区覆写；null = 跟随上级绑定
    val workspaceCwd: String? = null, // 会话级工作目录覆写；null = 跟随上级，"" = 显式根目录
    val loadedNodeStartIndex: Int = 0, // Absolute start index of currently loaded node window
    val totalMessageNodeCount: Int = 0, // Total node count stored in DB for this conversation
    val projectId: Uuid? = null,
    val interruptionReason: InterruptedGenerationReason? = null,
    val interruptionDetail: String? = null,
) {
    val hasOlderHistoryNodes: Boolean
        get() = loadedNodeStartIndex > 0

    val files: List<Uri>
        get() {
            return collectChatUploadFileUrls(messageNodes)
                .map { url -> url.toUri() }
        }

    /**
     *  当前选中的 message
     */
    val currentMessages
        get(): List<UIMessage> {
            return messageNodes.map { node -> node.messages[node.selectIndex] }
        }

    fun getMessageNodeByMessage(message: UIMessage): MessageNode? {
        return messageNodes.firstOrNull { node -> node.messages.contains(message) }
    }

    fun getMessageNodeByMessageId(messageId: Uuid): MessageNode? {
        return messageNodes.firstOrNull { node -> node.messages.any { it.id == messageId } }
    }

    fun updateCurrentMessages(messages: List<UIMessage>): Conversation {
        val existingNodes = this.messageNodes
        var newNodes: MutableList<MessageNode>? = null

        messages.forEachIndexed { index, message ->
            if (index < existingNodes.size) {
                val node = existingNodes[index]
                val selectedMessage = node.messages.getOrNull(node.selectIndex)
                if (selectedMessage === message || selectedMessage == message) {
                    return@forEachIndexed
                }

                val existingMessageIndex = node.messages.indexOfFirst { it.id == message.id }
                val updatedNode = if (existingMessageIndex >= 0) {
                    if (node.messages[existingMessageIndex] == message) {
                        node
                    } else {
                        val newMessages = node.messages.toMutableList()
                        newMessages[existingMessageIndex] = message
                        node.copy(messages = newMessages)
                    }
                } else {
                    val newMessages = node.messages.toMutableList()
                    newMessages.add(message)
                    node.copy(
                        messages = newMessages,
                        selectIndex = newMessages.lastIndex,
                    )
                }

                if (updatedNode !== node) {
                    val mutableNodes = newNodes ?: existingNodes.toMutableList().also { newNodes = it }
                    mutableNodes[index] = updatedNode
                }
            } else {
                val mutableNodes = newNodes ?: existingNodes.toMutableList().also { newNodes = it }
                mutableNodes.add(message.toMessageNode())
            }
        }

        val updatedNodes = newNodes ?: return this
        return this.copy(
            messageNodes = updatedNodes
        )
    }

    companion object {
        fun ofId(
            id: Uuid,
            assistantId: Uuid = DEFAULT_ASSISTANT_ID,
            messages: List<MessageNode> = emptyList(),
            projectId: Uuid? = null,
        ) = Conversation(
            id = id,
            assistantId = assistantId,
            messageNodes = messages,
            projectId = projectId,
        )
    }
}

/**
 * 继承创建分支时仍应属于当前会话的状态，避免不同分支入口各自复制字段后产生遗漏。
 */
internal fun Conversation.inheritForkStateFrom(source: Conversation): Conversation = copy(
    workspaceOverrideId = source.workspaceOverrideId,
    workspaceCwd = source.workspaceCwd,
    enabledModeIds = source.enabledModeIds,
    explicitSkillContexts = source.explicitSkillContexts,
    sessionMemories = source.sessionMemories,
    projectId = source.projectId,
)

@Serializable
data class MessageNode(
    val id: Uuid = Uuid.random(),
    val messages: List<UIMessage>,
    val selectIndex: Int = 0,
) {
    val currentMessage get() = if (messages.isEmpty() || selectIndex !in messages.indices) {
        throw IllegalStateException("MessageNode has no valid current message: messages.size=${messages.size}, selectIndex=$selectIndex")
    } else {
        messages[selectIndex]
    }

    val role get() = messages.firstOrNull()?.role ?: MessageRole.USER

    companion object {
        fun of(message: UIMessage) = MessageNode(
            messages = listOf(message),
            selectIndex = 0
        )
    }
}

fun UIMessage.toMessageNode(): MessageNode {
    return MessageNode(
        messages = listOf(this),
        selectIndex = 0
    )
}

/**
 * Checks whether the conversation contains valid content for memory consolidation
 * (at least one user message and at least one assistant message).
 */
fun Conversation.hasMessagesForConsolidation(): Boolean {
    val allMessages = messageNodes.mapNotNull { node ->
        node.messages.getOrNull(node.selectIndex)
    }

    if (allMessages.size != messageNodes.size) {
        return false
    }

    var hasUserMessage = false
    var hasAssistantMessage = false

    for (message in allMessages) {
        when (message.role) {
            MessageRole.USER -> hasUserMessage = true
            MessageRole.ASSISTANT -> hasAssistantMessage = true
            else -> Unit
        }

        if (hasUserMessage && hasAssistantMessage) {
            return true
        }
    }

    return false
}
