package com.listensync.audiobook.data.importer

object NaturalChapterOrder : Comparator<String> {
    override fun compare(first: String, second: String): Int {
        var a = 0
        var b = 0
        var leadingZeroOrder = 0
        while (a < first.length && b < second.length) {
            val aIsDigit = first[a].digitToIntOrNull() != null
            val bIsDigit = second[b].digitToIntOrNull() != null
            if (aIsDigit != bIsDigit) return if (aIsDigit) -1 else 1
            if (aIsDigit) {
                val endA = digitRunEnd(first, a)
                val endB = digitRunEnd(second, b)
                val significantA = skipZeroes(first, a, endA)
                val significantB = skipZeroes(second, b, endB)
                val lengthOrder = (endA - significantA).compareTo(endB - significantB)
                if (lengthOrder != 0) return lengthOrder
                for (offset in 0 until endA - significantA) {
                    val digitOrder = first[significantA + offset].digitToInt()
                        .compareTo(second[significantB + offset].digitToInt())
                    if (digitOrder != 0) return digitOrder
                }
                if (leadingZeroOrder == 0) {
                    leadingZeroOrder = (endA - a).compareTo(endB - b)
                }
                a = endA
                b = endB
            } else {
                val characterOrder = first[a].lowercaseChar().compareTo(second[b].lowercaseChar())
                if (characterOrder != 0) return characterOrder
                a++
                b++
            }
        }

        val remainingOrder = (first.length - a).compareTo(second.length - b)
        if (remainingOrder != 0) return remainingOrder
        if (leadingZeroOrder != 0) return leadingZeroOrder
        return first.compareTo(second)
    }

    private fun digitRunEnd(text: String, start: Int): Int {
        var end = start
        while (end < text.length && text[end].digitToIntOrNull() != null) end++
        return end
    }

    private fun skipZeroes(text: String, start: Int, end: Int): Int {
        var index = start
        while (index < end && text[index].digitToInt() == 0) index++
        return index
    }
}
