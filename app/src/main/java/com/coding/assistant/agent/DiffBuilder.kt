package com.coding.assistant.agent

object DiffBuilder {
    private const val CONTEXT_LINES = 3
    private const val MAX_TABLE_CELLS = 4_000_000L
    private const val MAX_LINES = 600

    fun build(filePath: String, original: String, modified: String): DiffHunk {
        val old = if (original.isEmpty()) emptyList() else original.lines()
        val new = if (modified.isEmpty()) emptyList() else modified.lines()
        val all = diff(old, new)
        return DiffHunk(
            filePath = filePath,
            hunks = collapse(all).take(MAX_LINES),
            added = all.count { it.type == DiffLineType.ADDITION },
            removed = all.count { it.type == DiffLineType.DELETION },
        )
    }

    private fun diff(old: List<String>, new: List<String>): List<DiffLine> {
        var head = 0
        while (head < old.size && head < new.size && old[head] == new[head]) head++
        var tail = 0
        while (tail < old.size - head && tail < new.size - head &&
            old[old.lastIndex - tail] == new[new.lastIndex - tail]
        ) tail++

        val out = ArrayList<DiffLine>(old.size + new.size)
        for (i in 0 until head) out += same(i, i, old[i])
        middle(old, new, head, old.size - tail, new.size - tail, out)
        for (k in tail downTo 1) out += same(old.size - k, new.size - k, old[old.size - k])
        return out
    }

    private fun middle(
        old: List<String>,
        new: List<String>,
        from: Int,
        oldEnd: Int,
        newEnd: Int,
        out: MutableList<DiffLine>,
    ) {
        val n = oldEnd - from
        val m = newEnd - from
        if (n.toLong() * m > MAX_TABLE_CELLS) {
            for (i in from until oldEnd) out += removed(i, old[i])
            for (j in from until newEnd) out += added(j, new[j])
            return
        }
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i][j] = if (old[from + i] == new[from + j]) lcs[i + 1][j + 1] + 1
                else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        var i = 0
        var j = 0
        while (i < n || j < m) {
            when {
                i < n && j < m && old[from + i] == new[from + j] -> {
                    out += same(from + i, from + j, old[from + i]); i++; j++
                }
                i < n && (j == m || lcs[i + 1][j] >= lcs[i][j + 1]) -> {
                    out += removed(from + i, old[from + i]); i++
                }
                else -> { out += added(from + j, new[from + j]); j++ }
            }
        }
    }

    private fun collapse(lines: List<DiffLine>): List<DiffLine> {
        val keep = BooleanArray(lines.size)
        lines.forEachIndexed { i, line ->
            if (line.type != DiffLineType.UNCHANGED) {
                for (k in maxOf(0, i - CONTEXT_LINES)..minOf(lines.lastIndex, i + CONTEXT_LINES)) keep[k] = true
            }
        }
        val out = ArrayList<DiffLine>()
        var skipped = 0
        lines.forEachIndexed { i, line ->
            if (keep[i]) {
                if (skipped > 0) out += DiffLine(DiffLineType.HEADER, null, null, "$skipped")
                skipped = 0
                out += line
            } else skipped++
        }
        if (skipped > 0 && out.isNotEmpty()) out += DiffLine(DiffLineType.HEADER, null, null, "$skipped")
        return out
    }

    private fun same(o: Int, n: Int, text: String) = DiffLine(DiffLineType.UNCHANGED, o + 1, n + 1, text)
    private fun removed(o: Int, text: String) = DiffLine(DiffLineType.DELETION, o + 1, null, text)
    private fun added(n: Int, text: String) = DiffLine(DiffLineType.ADDITION, null, n + 1, text)
}
