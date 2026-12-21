package me.rerere.rikkahub.ui.pages.chat

import kotlin.uuid.Uuid

internal data class ChatSendScrollRequest(
    val id: Long,
    val expectedMessageIndex: Int,
)

internal data class ChatSendScrollAnchor(
    val requestId: Long,
    val nodeId: Uuid,
)

internal data class ChatSendScrollMetrics(
    val totalItemsCount: Int,
    val viewportHeightPx: Int,
    val afterContentPaddingPx: Int,
    val userMessageHeightPx: Int,
    val trailingContentHeightPx: Int,
)

internal data class ChatSendScrollLayout(
    val visibleUserMessageHeightPx: Int,
    val userMessageScrollOffsetPx: Int,
    val dynamicSpacerHeightPx: Int,
    val replyAreaOverflowing: Boolean,
)

internal fun shouldLockSendScrollPosition(
    hasPendingRequest: Boolean,
    hasActiveAnchor: Boolean,
    initialAnimationDone: Boolean,
    replyAreaOverflowing: Boolean?,
    detachedByUser: Boolean = false,
): Boolean {
    if (hasPendingRequest) return true
    if (detachedByUser) return false
    return hasActiveAnchor && (!initialAnimationDone || replyAreaOverflowing != true)
}

internal fun shouldReleaseSendScrollAnchorWithoutJump(
    hasActiveAnchor: Boolean,
    initialAnimationDone: Boolean,
    detachedByUser: Boolean,
    dynamicSpacerHeightPx: Int,
    replyAreaOverflowing: Boolean?,
    bottomSpacerVisible: Boolean,
    hasVisibleItems: Boolean,
): Boolean {
    if (!hasActiveAnchor) return false
    if ((initialAnimationDone || detachedByUser) && replyAreaOverflowing == true && dynamicSpacerHeightPx <= 0) {
        return true
    }
    if (detachedByUser && hasVisibleItems && !bottomSpacerVisible) {
        return true
    }
    return false
}

internal fun resolveSendScrollLayout(
    viewportHeightPx: Int,
    userMessageHeightPx: Int,
    trailingContentHeightPx: Int,
    afterContentPaddingPx: Int,
): ChatSendScrollLayout {
    val safeViewportHeight = viewportHeightPx.coerceAtLeast(0)
    val safeUserMessageHeight = userMessageHeightPx.coerceAtLeast(0)
    val safeTrailingContentHeight = trailingContentHeightPx.coerceAtLeast(0)
    val safeAfterContentPadding = afterContentPaddingPx.coerceAtLeast(0)

    val maxVisibleUserMessageHeight = (safeViewportHeight / 8).coerceAtLeast(1)
    val visibleUserMessageHeight = if (safeUserMessageHeight == 0) {
        0
    } else {
        safeUserMessageHeight.coerceAtMost(maxVisibleUserMessageHeight)
    }
    val userMessageScrollOffset = (safeUserMessageHeight - visibleUserMessageHeight).coerceAtLeast(0)
    val fixedContentHeight = visibleUserMessageHeight +
        safeTrailingContentHeight +
        safeAfterContentPadding
    val dynamicSpacerHeight = (safeViewportHeight - fixedContentHeight).coerceAtLeast(0)

    return ChatSendScrollLayout(
        visibleUserMessageHeightPx = visibleUserMessageHeight,
        userMessageScrollOffsetPx = userMessageScrollOffset,
        dynamicSpacerHeightPx = dynamicSpacerHeight,
        replyAreaOverflowing = fixedContentHeight > safeViewportHeight,
    )
}

internal fun resolveSendScrollTrailingContentHeightPx(
    anchorIndex: Int,
    messageItemHeightsPx: List<Int>,
    loading: Boolean,
    loadingIndicatorHeightPx: Int,
    bottomMarkerHeightPx: Int,
    itemSpacingPx: Int,
): Int {
    if (anchorIndex !in messageItemHeightsPx.indices) return 0

    val spacing = itemSpacingPx.coerceAtLeast(0)
    var height = 0
    for (index in (anchorIndex + 1) until messageItemHeightsPx.size) {
        height += spacing + messageItemHeightsPx[index].coerceAtLeast(0)
    }
    if (loading) {
        height += spacing + loadingIndicatorHeightPx.coerceAtLeast(0)
    }
    height += spacing + bottomMarkerHeightPx.coerceAtLeast(0)
    return height
}
