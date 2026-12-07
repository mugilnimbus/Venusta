package com.venusta.app.data

/**
 * Chooses the stored position of every item of one list. Positions ascend in list order (index 0 has the smallest).
 *
 * Items that are already stored keep their position when they still stand in the same relative order (the longest
 * increasing run of their old positions). The other items get positions in the gaps around them: before the first
 * kept item, between two kept items, or after the last. So adding at the front or the end, editing (which moves an
 * item to the front) and deleting change only the items involved. When a gap has no free position left, the whole
 * list is renumbered (rare).
 */
internal object RecordOrder {
    const val GAP: Long = 1L shl 20
    private const val LIMIT: Long = 1L shl 60

    /** [stored] holds each item's current position, or null when the item is not stored yet. */
    fun assign(stored: List<Long?>): LongArray {
        val size = stored.size
        if (stored.any { it != null && (it > LIMIT || it < -LIMIT) }) return renumber(size)
        val anchors = longestIncreasing(stored)
        if (anchors.isEmpty()) return renumber(size)
        val result = LongArray(size)
        for (index in anchors) result[index] = stored[index]!!

        val first = anchors.first()
        for (index in 0 until first) result[index] = result[first] - GAP * (first - index)
        for (t in 0 until anchors.size - 1) {
            val low = anchors[t]
            val high = anchors[t + 1]
            val count = high - low - 1
            if (count == 0) continue
            val span = result[high] - result[low]
            if (span <= count) return renumber(size)
            val step = span / (count + 1)
            for (j in 1..count) result[low + j] = result[low] + step * j
        }
        val last = anchors.last()
        for (index in last + 1 until size) result[index] = result[last] + GAP * (index - last)

        if (result.any { it > LIMIT || it < -LIMIT }) return renumber(size)
        return result
    }

    private fun renumber(size: Int): LongArray = LongArray(size) { it * GAP }

    /** Indices (ascending) of a longest strictly increasing subsequence of the non-null values. O(n log n). */
    private fun longestIncreasing(values: List<Long?>): List<Int> {
        val tailIndex = IntArray(values.size)
        val previous = IntArray(values.size) { -1 }
        var length = 0
        for (index in values.indices) {
            val value = values[index] ?: continue
            var low = 0
            var high = length
            while (low < high) {
                val mid = (low + high) ushr 1
                if (values[tailIndex[mid]]!! < value) low = mid + 1 else high = mid
            }
            if (low > 0) previous[index] = tailIndex[low - 1]
            tailIndex[low] = index
            if (low == length) length++
        }
        if (length == 0) return emptyList()
        val result = IntArray(length)
        var cursor = tailIndex[length - 1]
        for (slot in length - 1 downTo 0) {
            result[slot] = cursor
            cursor = previous[cursor]
        }
        return result.toList()
    }
}
