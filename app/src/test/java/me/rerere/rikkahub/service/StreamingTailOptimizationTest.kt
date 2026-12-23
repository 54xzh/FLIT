package me.rerere.rikkahub.service

import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.collectChatUploadFileUrls
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.ui.components.message.IncrementalChatProcessDisplayPlanner
import me.rerere.rikkahub.ui.components.message.planChatProcessDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class StreamingTailOptimizationTest {

    @Test
    fun `updateCurrentMessages preserves reference identity for unchanged historical nodes`() {
        val assistantId = Uuid.random()
        val initialNodes = (0 until 50).map { i ->
            UIMessage(
                role = if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
                parts = listOf(UIMessagePart.Text("message-$i")),
            ).toMessageNode()
        }
        val conversation = Conversation(
            assistantId = assistantId,
            messageNodes = initialNodes,
        )

        // Identical messages list returns the exact same Conversation instance
        val unchanged = conversation.updateCurrentMessages(conversation.currentMessages)
        assertSame(conversation, unchanged)

        // Updating only the trailing assistant message preserves every historical MessageNode reference
        val updatedMessages = conversation.currentMessages.toMutableList()
        val lastMessage = updatedMessages.last()
        updatedMessages[updatedMessages.lastIndex] = lastMessage.copy(
            parts = listOf(UIMessagePart.Text("message-49 streaming delta")),
        )

        val updatedConversation = conversation.updateCurrentMessages(updatedMessages)
        assertEquals(initialNodes.size, updatedConversation.messageNodes.size)
        for (i in 0 until initialNodes.lastIndex) {
            assertSame("Historical node $i must keep reference identity", initialNodes[i], updatedConversation.messageNodes[i])
        }
        assertNotSame(initialNodes.last(), updatedConversation.messageNodes.last())
        assertEquals(
            "message-49 streaming delta",
            (updatedConversation.messageNodes.last().currentMessage.parts.first() as UIMessagePart.Text).text,
        )

        // Appending a new node also preserves all existing node references
        val appendedMessage = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult(
                    toolCallId = "call_1",
                    toolName = "search_web",
                    content = JsonPrimitive("ok"),
                    arguments = JsonPrimitive("{}"),
                ),
            ),
        )
        val appendedConversation = updatedConversation.updateCurrentMessages(updatedMessages + appendedMessage)
        assertEquals(initialNodes.size + 1, appendedConversation.messageNodes.size)
        for (i in updatedConversation.messageNodes.indices) {
            assertSame(
                "Existing node $i must keep reference identity after append",
                updatedConversation.messageNodes[i],
                appendedConversation.messageNodes[i],
            )
        }
    }

    @Test
    fun `hasGenerationDraftStructuralChange matches full snapshot semantics`() {
        val assistantA = Uuid.random()
        val assistantB = Uuid.random()
        val userNode = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("hello")),
        ).toMessageNode()
        val assistantBase = UIMessage(
            role = MessageRole.ASSISTANT,
            speakerAssistantId = assistantA,
            parts = listOf(
                UIMessagePart.Reasoning("thinking"),
                UIMessagePart.Text("hi"),
            ),
        ).toMessageNode()

        // Text / reasoning delta on trailing node is NOT a structural change
        val textDelta = assistantBase.copy(
            messages = listOf(
                assistantBase.currentMessage.copy(
                    parts = listOf(
                        UIMessagePart.Reasoning("thinking more"),
                        UIMessagePart.Text("hi there"),
                    ),
                ),
            ),
        )
        assertFalse(hasGenerationDraftStructuralChange(listOf(userNode, assistantBase), listOf(userNode, textDelta)))

        // Adding a ToolCall IS a structural change
        val withToolCall = assistantBase.copy(
            messages = listOf(
                assistantBase.currentMessage.copy(
                    parts = listOf(
                        UIMessagePart.ToolCall("call_1", "read_file", "{\"path\":\"a"),
                    ),
                ),
            ),
        )
        assertTrue(hasGenerationDraftStructuralChange(listOf(userNode, assistantBase), listOf(userNode, withToolCall)))

        // Growing ToolCall arguments is NOT a structural change
        val withLongerArgs = withToolCall.copy(
            messages = listOf(
                withToolCall.currentMessage.copy(
                    parts = listOf(
                        UIMessagePart.ToolCall("call_1", "read_file", "{\"path\":\"app/README.md\"}"),
                    ),
                ),
            ),
        )
        assertFalse(hasGenerationDraftStructuralChange(listOf(userNode, withToolCall), listOf(userNode, withLongerArgs)))

        // ToolApproval state flip IS a structural change
        val approvalPending = assistantBase.copy(
            messages = listOf(
                assistantBase.currentMessage.copy(
                    parts = listOf(
                        UIMessagePart.ToolApproval(
                            toolCallId = "call_1",
                            toolName = "run_cmd",
                            state = ToolApprovalState.Pending,
                        ),
                    ),
                ),
            ),
        )
        val approvalApproved = assistantBase.copy(
            messages = listOf(
                assistantBase.currentMessage.copy(
                    parts = listOf(
                        UIMessagePart.ToolApproval(
                            toolCallId = "call_1",
                            toolName = "run_cmd",
                            state = ToolApprovalState.Approved,
                        ),
                    ),
                ),
            ),
        )
        assertTrue(hasGenerationDraftStructuralChange(listOf(userNode, approvalPending), listOf(userNode, approvalApproved)))

        // Speaker change IS a structural change
        val differentSpeaker = assistantBase.copy(
            messages = listOf(assistantBase.currentMessage.copy(speakerAssistantId = assistantB)),
        )
        assertTrue(hasGenerationDraftStructuralChange(listOf(userNode, assistantBase), listOf(userNode, differentSpeaker)))

        // Node count change IS a structural change
        val toolNode = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult("call_1", "read_file", JsonPrimitive("ok"), JsonPrimitive("{}")),
            ),
        ).toMessageNode()
        assertTrue(hasGenerationDraftStructuralChange(listOf(userNode, withToolCall), listOf(userNode, withToolCall, toolNode)))
    }

    @Test
    fun `findDeletedChatFiles matches quadratic baseline`() {
        val oldFiles = (0 until 50).map { "file:///data/user/0/app/files/upload/file_$it.png" }
        val newFiles = oldFiles.filterIndexed { index, _ -> index % 5 != 0 }

        val expected = oldFiles.filter { file -> newFiles.none { it == file } }
        val actual = findDeletedChatFiles(oldFiles, newFiles)

        assertEquals(expected, actual)
        assertEquals(10, actual.size)
        assertTrue(findDeletedChatFiles(emptyList(), newFiles).isEmpty())
        assertTrue(findDeletedChatFiles(oldFiles, oldFiles).isEmpty())
    }

    @Test
    fun `incremental display planner matches full planner across streaming tool calls speaker changes and interruptions`() {
        val planner = IncrementalChatProcessDisplayPlanner()
        val speakerA = Uuid.random()
        val speakerB = Uuid.random()
        val markerText = "\n\n<app_context>The user stopped the output.</app_context>"

        // Historical conversation with interrupted turn and tool calls
        val history = mutableListOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("turn 1"))).toMessageNode(),
            UIMessage(
                role = MessageRole.ASSISTANT,
                speakerAssistantId = speakerA,
                parts = listOf(
                    UIMessagePart.Reasoning("hist reasoning"),
                    UIMessagePart.ToolCall("h1", "search_web", "{}"),
                ),
            ).toMessageNode(),
            UIMessage(
                role = MessageRole.TOOL,
                parts = listOf(UIMessagePart.ToolResult("h1", "search_web", JsonPrimitive("interrupted"), JsonPrimitive("{}"))),
            ).toMessageNode(),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text(markerText))).toMessageNode(),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("turn 2"))).toMessageNode(),
            UIMessage(
                role = MessageRole.ASSISTANT,
                speakerAssistantId = speakerA,
                parts = listOf(UIMessagePart.Text("turn 2 answer")),
            ).toMessageNode(),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("turn 3 active"))).toMessageNode(),
        )

        fun assertMatchesFull(nodes: List<MessageNode>, keepTrailingVisible: Boolean) {
            val expected = planChatProcessDisplay(nodes, keepTrailingProcessOwnerVisible = keepTrailingVisible)
            val actual = planner.plan(nodes, keepTrailingProcessOwnerVisible = keepTrailingVisible)
            assertEquals(expected, actual)
        }

        // Step 1: initial turn with process-only assistant
        val step1Assistant = UIMessage(
            role = MessageRole.ASSISTANT,
            speakerAssistantId = speakerA,
            parts = listOf(UIMessagePart.Reasoning("thinking...")),
        ).toMessageNode()
        val nodes1 = history + step1Assistant
        assertMatchesFull(nodes1, keepTrailingVisible = false)

        // Step 2: assistant emits tool call (same prefix references)
        val step2Assistant = step1Assistant.copy(
            messages = listOf(
                step1Assistant.currentMessage.copy(
                    parts = listOf(
                        UIMessagePart.Reasoning("thinking more"),
                        UIMessagePart.ToolCall("c1", "search_web", "{\"q\":\"flit\"}"),
                    ),
                ),
            ),
        )
        val nodes2 = history + step2Assistant
        assertMatchesFull(nodes2, keepTrailingVisible = false)

        // Step 3: tool result arrives
        val toolResult = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(UIMessagePart.ToolResult("c1", "search_web", JsonPrimitive("result"), JsonPrimitive("{}"))),
        ).toMessageNode()
        val nodes3 = history + step2Assistant + toolResult
        assertMatchesFull(nodes3, keepTrailingVisible = false)
        assertMatchesFull(nodes3, keepTrailingVisible = true)

        // Step 4: same speaker produces final text (attaches previous process blocks)
        val finalAnswerA = UIMessage(
            role = MessageRole.ASSISTANT,
            speakerAssistantId = speakerA,
            parts = listOf(UIMessagePart.Text("Here is the result")),
        ).toMessageNode()
        val nodes4 = history + step2Assistant + toolResult + finalAnswerA
        assertMatchesFull(nodes4, keepTrailingVisible = false)
        assertMatchesFull(nodes4, keepTrailingVisible = true)

        // Step 5: different speaker replies in group chat
        val speakerBReply = UIMessage(
            role = MessageRole.ASSISTANT,
            speakerAssistantId = speakerB,
            parts = listOf(UIMessagePart.Reasoning("B thinking")),
        ).toMessageNode()
        val nodes5 = nodes4 + speakerBReply
        assertMatchesFull(nodes5, keepTrailingVisible = false)
        assertMatchesFull(nodes5, keepTrailingVisible = true)

        // Step 6: trailing interrupted marker added
        val trailingMarker = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text(markerText)),
        ).toMessageNode()
        val nodes6 = nodes5 + trailingMarker
        assertMatchesFull(nodes6, keepTrailingVisible = false)
        assertMatchesFull(nodes6, keepTrailingVisible = true)

        // Step 7: historical node edited (prefix invalidation)
        val editedHistory = history.toMutableList()
        editedHistory[0] = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("edited turn 1")),
        ).toMessageNode()
        val nodes7 = editedHistory + step2Assistant + toolResult + finalAnswerA
        assertMatchesFull(nodes7, keepTrailingVisible = true)

        // Step 8: empty list
        assertMatchesFull(emptyList(), keepTrailingVisible = false)
    }

    @Test
    fun `microbenchmark 200 streaming chunks on 300-node conversation with 50 attachments`() {
        val assistantId = Uuid.random()
        val baseNodes = (0 until 299).map { index ->
            val role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT
            val parts = mutableListOf<UIMessagePart>(
                UIMessagePart.Text("Historical message content at index $index"),
            )
            if (index < 100 && index % 2 == 0) {
                parts.add(
                    UIMessagePart.Image("file:///data/user/0/me.rerere.rikkahub/files/upload/att_$index.png"),
                )
            }
            if (role == MessageRole.ASSISTANT && index % 6 == 1) {
                parts.add(0, UIMessagePart.Reasoning("Historical reasoning $index"))
            }
            UIMessage(role = role, parts = parts).toMessageNode()
        }
        val streamingAssistantId = Uuid.random()
        val initialStreamingNode = UIMessage(
            id = streamingAssistantId,
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("Start")),
        ).toMessageNode()

        val initialConversation = Conversation(
            assistantId = assistantId,
            messageNodes = baseNodes + initialStreamingNode,
        )
        assertEquals(300, initialConversation.messageNodes.size)
        assertEquals(50, collectChatUploadFileUrls(initialConversation.messageNodes).size)

        val chunks = (1..200).map { chunkIndex ->
            val baseCurrent = initialConversation.currentMessages.toMutableList()
            baseCurrent[baseCurrent.lastIndex] = UIMessage(
                id = streamingAssistantId,
                role = MessageRole.ASSISTANT,
                parts = listOf(UIMessagePart.Text("Start " + "token ".repeat(chunkIndex))),
            )
            baseCurrent
        }

        fun naiveUpdateCurrentMessages(conv: Conversation, messages: List<UIMessage>): Conversation {
            val newNodes = conv.messageNodes.toMutableList()
            messages.forEachIndexed { index, message ->
                val node = newNodes.getOrElse(index) { message.toMessageNode() }
                val newMessages = node.messages.toMutableList()
                var newMessageIndex = node.selectIndex
                if (newMessages.any { it.id == message.id }) {
                    newMessages[newMessages.indexOfFirst { it.id == message.id }] = message
                } else {
                    newMessages.add(message)
                    newMessageIndex = newMessages.lastIndex
                }
                val newNode = node.copy(messages = newMessages, selectIndex = newMessageIndex)
                if (index > newNodes.lastIndex) newNodes.add(newNode) else newNodes[index] = newNode
            }
            return conv.copy(messageNodes = newNodes)
        }

        fun naiveDraftSnapshotChanged(prev: Conversation, next: Conversation): Boolean {
            fun snapshot(conv: Conversation): Pair<List<String>, List<String>> {
                val msgs = conv.currentMessages
                val messageKeys = msgs.map { "${it.id}:${it.role}:${it.speakerAssistantId}:${it.speakerSeatId}" }
                val processKeys = msgs.flatMapIndexed { idx, msg ->
                    msg.parts.mapNotNull { part -> toolPartPersistenceKey(idx, part) }
                }
                return messageKeys to processKeys
            }
            return snapshot(prev) != snapshot(next)
        }

        fun naiveCheckFilesDelete(prev: Conversation, next: Conversation): List<String> {
            val oldFiles = collectChatUploadFileUrls(prev.messageNodes)
            val newFiles = collectChatUploadFileUrls(next.messageNodes)
            return oldFiles.filter { file -> newFiles.none { it == file } }
        }

        // Warmup JIT
        repeat(20) { i ->
            val prev = initialConversation
            val next = prev.updateCurrentMessages(chunks[i])
            hasGenerationDraftStructuralChange(prev.messageNodes, next.messageNodes)
            IncrementalChatProcessDisplayPlanner().plan(next.messageNodes, keepTrailingProcessOwnerVisible = false)
            val naiveNext = naiveUpdateCurrentMessages(prev, chunks[i])
            naiveDraftSnapshotChanged(prev, naiveNext)
            naiveCheckFilesDelete(prev, naiveNext)
            planChatProcessDisplay(naiveNext.messageNodes, keepTrailingProcessOwnerVisible = false)
        }

        // Measure baseline (naive full-history per chunk)
        var baselineConv = initialConversation
        val baselineStartNs = System.nanoTime()
        var baselineChecksum = 0
        for (chunk in chunks) {
            val updated = naiveUpdateCurrentMessages(baselineConv, chunk)
            if (naiveDraftSnapshotChanged(baselineConv, updated)) baselineChecksum++
            baselineChecksum += naiveCheckFilesDelete(baselineConv, updated).size
            val plan = planChatProcessDisplay(updated.messageNodes, keepTrailingProcessOwnerVisible = false)
            baselineChecksum += plan.hiddenNodeIndexes.size
            baselineConv = updated
        }
        val baselineMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0

        // Measure optimized (incremental tail updates, bypassed streaming checkFilesDelete, prefix planner)
        var optimizedConv = initialConversation
        val incrementalPlanner = IncrementalChatProcessDisplayPlanner()
        val optimizedStartNs = System.nanoTime()
        var optimizedChecksum = 0
        for (chunk in chunks) {
            val updated = optimizedConv.updateCurrentMessages(chunk)
            if (hasGenerationDraftStructuralChange(optimizedConv.messageNodes, updated.messageNodes)) {
                optimizedChecksum++
            }
            // Streaming chunks bypass checkFilesDelete; only plan incrementally
            val plan = incrementalPlanner.plan(updated.messageNodes, keepTrailingProcessOwnerVisible = false)
            optimizedChecksum += plan.hiddenNodeIndexes.size
            optimizedConv = updated
        }
        val optimizedMs = (System.nanoTime() - optimizedStartNs) / 1_000_000.0

        // Also verify non-streaming HashSet file diffing
        val allUrls = collectChatUploadFileUrls(optimizedConv.messageNodes)
        val afterDeleteUrls = allUrls.drop(1)
        assertEquals(listOf(allUrls.first()), findDeletedChatFiles(allUrls, afterDeleteUrls))

        println(
            "StreamingTailOptimizationBenchmark (300 nodes, 50 attachments, 200 chunks): " +
                "baseline=%.2f ms, optimized=%.2f ms, speedup=%.2fx".format(
                    baselineMs,
                    optimizedMs,
                    baselineMs / optimizedMs.coerceAtLeast(0.01),
                )
        )

        assertEquals(baselineChecksum, optimizedChecksum)
        assertTrue(
            "Expected optimized path ($optimizedMs ms) to be significantly faster than baseline ($baselineMs ms)",
            optimizedMs < baselineMs,
        )
    }
}
