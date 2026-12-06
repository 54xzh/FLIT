package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAutoFollowScrollPolicyTest {

    @Test
    fun isChatListCloseToBottom_subtractsAfterContentPadding() {
        // viewportEndOffset = 2200, afterContentPadding = 564 => contentViewportEnd = 1636
        // User scrolled up by 120px => ScrollBottomKey bottom is at 1756 (still < 2200, but 120px past content bottom)
        val atBottom = isChatListCloseToBottom(
            totalItemsCount = 5,
            lastVisibleItemIndex = 4,
            lastVisibleItemKey = "ScrollBottomKey",
            expectedBottomKey = "ScrollBottomKey",
            lastVisibleItemBottomPx = 1756,
            viewportEndOffsetPx = 2200,
            afterContentPaddingPx = 564,
            canScrollForward = true,
            thresholdPx = 48,
        )

        assertFalse(atBottom)
    }

    @Test
    fun isChatListCloseToBottom_returnsTrueWithinThresholdOfContentBottom() {
        // contentViewportEnd = 2200 - 564 = 1636, itemBottom = 1660 => 24px <= 48px
        val atBottom = isChatListCloseToBottom(
            totalItemsCount = 5,
            lastVisibleItemIndex = 4,
            lastVisibleItemKey = "ScrollBottomKey",
            expectedBottomKey = "ScrollBottomKey",
            lastVisibleItemBottomPx = 1660,
            viewportEndOffsetPx = 2200,
            afterContentPaddingPx = 564,
            canScrollForward = true,
            thresholdPx = 48,
        )

        assertTrue(atBottom)
    }

    @Test
    fun isChatListCloseToBottom_rejectsNonBottomKeyWhenScrollBottomScrolledOffscreen() {
        // ScrollBottomKey and LoadingIndicatorKey scrolled offscreen; last visible item is last message
        val atBottom = isChatListCloseToBottom(
            totalItemsCount = 6,
            lastVisibleItemIndex = 3,
            lastVisibleItemKey = "last-message-id",
            expectedBottomKey = "ScrollBottomKey",
            lastVisibleItemBottomPx = 2190,
            viewportEndOffsetPx = 2200,
            afterContentPaddingPx = 564,
            canScrollForward = true,
            thresholdPx = 48,
        )

        assertFalse(atBottom)
    }

    @Test
    fun isChatListCloseToBottom_returnsTrueWhenCannotScrollForward() {
        val atBottom = isChatListCloseToBottom(
            totalItemsCount = 3,
            lastVisibleItemIndex = 2,
            lastVisibleItemKey = "ScrollBottomKey",
            expectedBottomKey = "ScrollBottomKey",
            lastVisibleItemBottomPx = 1636,
            viewportEndOffsetPx = 2200,
            afterContentPaddingPx = 564,
            canScrollForward = false,
            thresholdPx = 48,
        )

        assertTrue(atBottom)
    }

    @Test
    fun upwardUserScrollDetachesAndDoesNotReattachOnFingerLiftEvenNearBottom() {
        val following = ChatAutoFollowState(
            userScrolledAway = false,
            shouldAutoFollowGeneration = true,
        )

        // Finger drags downward (deltaY > 0 => viewport scrolls up)
        val detached = following.onUserScrollInput(
            deltaY = 12f,
            minDownwardDragToReattachPx = 24f,
        )
        assertTrue(detached.userScrolledAway)
        assertFalse(detached.shouldAutoFollowGeneration)

        // Finger lifts while still within bottom threshold: must stay detached
        val afterLift = detached.onScrollObserved(
            isTouching = false,
            isScrollInProgress = false,
            movedAwayFromBottom = false,
            isAtBottom = true,
        )
        assertTrue(afterLift.userScrolledAway)
        assertFalse(afterLift.shouldAutoFollowGeneration)
    }

    @Test
    fun tinyDownwardJitterAfterUpwardScrollDoesNotReattach() {
        val detached = ChatAutoFollowState(
            userScrolledAway = false,
            shouldAutoFollowGeneration = true,
        )
            .onUserScrollInput(deltaY = 20f, minDownwardDragToReattachPx = 24f)
            .onUserScrollInput(deltaY = -4f, minDownwardDragToReattachPx = 24f)

        val afterLift = detached.onScrollObserved(
            isTouching = false,
            isScrollInProgress = false,
            movedAwayFromBottom = false,
            isAtBottom = true,
        )

        assertTrue(afterLift.userScrolledAway)
        assertFalse(afterLift.shouldAutoFollowGeneration)
    }

    @Test
    fun intentionalDownwardScrollToBottomReattachesOnlyAfterScrollSettles() {
        val detached = ChatAutoFollowState(
            userScrolledAway = true,
            shouldAutoFollowGeneration = false,
        )
            .onUserScrollInput(deltaY = -16f, minDownwardDragToReattachPx = 24f)
            .onUserScrollInput(deltaY = -16f, minDownwardDragToReattachPx = 24f)

        // Still scrolling -> do not reattach yet
        val whileScrolling = detached.onScrollObserved(
            isTouching = false,
            isScrollInProgress = true,
            movedAwayFromBottom = false,
            isAtBottom = true,
        )
        assertTrue(whileScrolling.userScrolledAway)
        assertFalse(whileScrolling.shouldAutoFollowGeneration)

        // Settled at bottom -> reattach
        val settledAtBottom = whileScrolling.onScrollObserved(
            isTouching = false,
            isScrollInProgress = false,
            movedAwayFromBottom = false,
            isAtBottom = true,
        )
        assertFalse(settledAtBottom.userScrolledAway)
        assertTrue(settledAtBottom.shouldAutoFollowGeneration)
    }

    @Test
    fun downwardScrollStoppingAwayFromBottomClearsIntentAndStaysDetached() {
        val scrollingDown = ChatAutoFollowState(
            userScrolledAway = true,
            shouldAutoFollowGeneration = false,
        ).onUserScrollInput(deltaY = -40f, minDownwardDragToReattachPx = 24f)

        val settledMidway = scrollingDown.onScrollObserved(
            isTouching = false,
            isScrollInProgress = false,
            movedAwayFromBottom = false,
            isAtBottom = false,
        )
        assertTrue(settledMidway.userScrolledAway)
        assertFalse(settledMidway.shouldAutoFollowGeneration)
        assertFalse(settledMidway.sawUserScrollTowardBottom)

        // Even if content later shrinks so isAtBottom becomes true, stale downward intent must not reattach
        val afterContentShrink = settledMidway.onScrollObserved(
            isTouching = false,
            isScrollInProgress = false,
            movedAwayFromBottom = false,
            isAtBottom = true,
        )
        assertTrue(afterContentShrink.userScrolledAway)
        assertFalse(afterContentShrink.shouldAutoFollowGeneration)
    }

    @Test
    fun shouldRequestAutoFollowScroll_blocksWhileUserTouchingOrAtExactBottom() {
        val following = ChatAutoFollowState(
            userScrolledAway = false,
            shouldAutoFollowGeneration = true,
        )

        assertFalse(
            following.shouldRequestAutoFollowScroll(
                loading = true,
                isTouching = true,
                isScrollInProgress = false,
                canScrollForward = true,
                hasVisibleItems = true,
            )
        )
        assertFalse(
            following.shouldRequestAutoFollowScroll(
                loading = true,
                isTouching = false,
                isScrollInProgress = false,
                canScrollForward = false,
                hasVisibleItems = true,
            )
        )
        assertTrue(
            following.shouldRequestAutoFollowScroll(
                loading = true,
                isTouching = false,
                isScrollInProgress = false,
                canScrollForward = true,
                hasVisibleItems = true,
            )
        )
    }
}
