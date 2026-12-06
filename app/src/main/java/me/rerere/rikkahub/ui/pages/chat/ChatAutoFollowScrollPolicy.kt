package me.rerere.rikkahub.ui.pages.chat

internal data class ChatAutoFollowState(
    val userScrolledAway: Boolean = false,
    val shouldAutoFollowGeneration: Boolean = false,
    val sawUserScrollTowardBottom: Boolean = false,
    val accumulatedDownwardDragPx: Float = 0f,
)

internal fun isChatListCloseToBottom(
    totalItemsCount: Int,
    lastVisibleItemIndex: Int?,
    lastVisibleItemKey: Any?,
    expectedBottomKey: Any,
    lastVisibleItemBottomPx: Int?,
    viewportEndOffsetPx: Int,
    afterContentPaddingPx: Int,
    canScrollForward: Boolean,
    thresholdPx: Int,
): Boolean {
    if (totalItemsCount <= 0) return false
    if (!canScrollForward) return true
    if (lastVisibleItemIndex != totalItemsCount - 1) return false
    if (lastVisibleItemKey != expectedBottomKey) return false
    val itemBottom = lastVisibleItemBottomPx ?: return false
    val contentViewportEnd = viewportEndOffsetPx - afterContentPaddingPx.coerceAtLeast(0)
    return itemBottom - contentViewportEnd <= thresholdPx.coerceAtLeast(0)
}

internal fun ChatAutoFollowState.onUserScrollInput(
    deltaY: Float,
    minDownwardDragToReattachPx: Float,
): ChatAutoFollowState {
    return when {
        deltaY > 0f -> copy(
            userScrolledAway = true,
            shouldAutoFollowGeneration = false,
            sawUserScrollTowardBottom = false,
            accumulatedDownwardDragPx = 0f,
        )

        deltaY < 0f -> {
            val nextAccumulated = accumulatedDownwardDragPx + (-deltaY)
            copy(
                accumulatedDownwardDragPx = nextAccumulated,
                sawUserScrollTowardBottom = sawUserScrollTowardBottom ||
                    nextAccumulated >= minDownwardDragToReattachPx.coerceAtLeast(0f),
            )
        }

        else -> this
    }
}

internal fun ChatAutoFollowState.onScrollObserved(
    isTouching: Boolean,
    isScrollInProgress: Boolean,
    movedAwayFromBottom: Boolean,
    isAtBottom: Boolean,
): ChatAutoFollowState {
    if (isScrollInProgress && movedAwayFromBottom) {
        return copy(
            userScrolledAway = true,
            shouldAutoFollowGeneration = false,
            sawUserScrollTowardBottom = false,
            accumulatedDownwardDragPx = 0f,
        )
    }

    if (!isTouching && !isScrollInProgress) {
        return if (userScrolledAway && sawUserScrollTowardBottom && isAtBottom) {
            ChatAutoFollowState(
                userScrolledAway = false,
                shouldAutoFollowGeneration = true,
                sawUserScrollTowardBottom = false,
                accumulatedDownwardDragPx = 0f,
            )
        } else if (sawUserScrollTowardBottom || accumulatedDownwardDragPx > 0f) {
            copy(
                sawUserScrollTowardBottom = false,
                accumulatedDownwardDragPx = 0f,
            )
        } else {
            this
        }
    }

    return this
}

internal fun ChatAutoFollowState.shouldRequestAutoFollowScroll(
    loading: Boolean,
    isTouching: Boolean,
    isScrollInProgress: Boolean,
    canScrollForward: Boolean,
    hasVisibleItems: Boolean,
): Boolean {
    return loading &&
        !isTouching &&
        !isScrollInProgress &&
        shouldAutoFollowGeneration &&
        !userScrolledAway &&
        canScrollForward &&
        hasVisibleItems
}
