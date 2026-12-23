package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal const val DEFAULT_MAX_CONCURRENT_TOOL_CALLS = 5

internal sealed interface ToolExecutionPhase<out T> {
    data class Parallel<T>(val items: List<IndexedValue<T>>) : ToolExecutionPhase<T>
    data class Sequential<T>(val item: IndexedValue<T>) : ToolExecutionPhase<T>
}

/**
 * Partitions [items] into contiguous parallel-safe runs separated by sequential barriers,
 * preserving each element's original index.
 */
internal fun <T> partitionToolExecutionPhases(
    items: List<T>,
    isParallelSafe: (T) -> Boolean,
): List<ToolExecutionPhase<T>> {
    if (items.isEmpty()) return emptyList()
    val phases = mutableListOf<ToolExecutionPhase<T>>()
    var currentParallel = mutableListOf<IndexedValue<T>>()

    items.forEachIndexed { index, item ->
        val indexed = IndexedValue(index, item)
        if (isParallelSafe(item)) {
            currentParallel.add(indexed)
        } else {
            if (currentParallel.isNotEmpty()) {
                phases.add(ToolExecutionPhase.Parallel(currentParallel))
                currentParallel = mutableListOf()
            }
            phases.add(ToolExecutionPhase.Sequential(indexed))
        }
    }

    if (currentParallel.isNotEmpty()) {
        phases.add(ToolExecutionPhase.Parallel(currentParallel))
    }

    return phases
}

/**
 * Executes [items] in original order using a phased barrier scheduler:
 * - Contiguous parallel-safe runs execute concurrently inside [coroutineScope], bounded by [maxConcurrency].
 * - Any non-parallel-safe item acts as a barrier: the active parallel batch is awaited before the barrier runs sequentially.
 * - Results are returned in the exact input order of [items].
 */
internal suspend fun <T, R> executeWithPhasedBarrier(
    items: List<T>,
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENT_TOOL_CALLS,
    isParallelSafe: (T) -> Boolean,
    executeParallel: suspend (index: Int, item: T) -> R,
    executeSequential: suspend (index: Int, item: T) -> R,
): List<R> {
    if (items.isEmpty()) return emptyList()

    val results = arrayOfNulls<Any?>(items.size)
    val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
    val phases = partitionToolExecutionPhases(items, isParallelSafe)

    for (phase in phases) {
        when (phase) {
            is ToolExecutionPhase.Sequential -> {
                val (index, item) = phase.item
                results[index] = executeSequential(index, item)
            }

            is ToolExecutionPhase.Parallel -> {
                if (phase.items.size == 1) {
                    val (index, item) = phase.items[0]
                    results[index] = semaphore.withPermit {
                        executeParallel(index, item)
                    }
                } else {
                    val batchResults = coroutineScope {
                        phase.items.map { (index, item) ->
                            async {
                                semaphore.withPermit {
                                    index to executeParallel(index, item)
                                }
                            }
                        }.awaitAll()
                    }
                    batchResults.forEach { (index, result) ->
                        results[index] = result
                    }
                }
            }
        }
    }

    return List(items.size) { index ->
        @Suppress("UNCHECKED_CAST")
        results[index] as R
    }
}
