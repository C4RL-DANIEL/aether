package dev.aether.ai.data

/**
 * A small, hand-written clean-up pass for raw OCR text.
 *
 * This is deliberately not a model. It is a fixed set of rules compiled into
 * the app, so it costs nothing, runs instantly, works offline and can never
 * leak a photo anywhere. It is also, by construction, approximate: it guesses
 * at the shape of the page and it will sometimes guess wrong. That trade is the
 * point — raw ML Kit output is a pile of lines, and a pile of lines is a poor
 * prompt.
 *
 * What it fixes, in order:
 *  - hyphenated wraps ("inter-\nnational" -> "international")
 *  - lines broken mid-sentence, rejoined into paragraphs
 *  - obvious noise lines (a lone "|", "~~", stray punctuation)
 *  - repeated lines that recognition emitted twice
 *  - ragged whitespace
 *
 * What it does not do: fix spelling, correct misread characters, or recover
 * layout. If the scan was bad, this makes bad text tidier, not correct.
 */
object OcrSense {

    private val hyphenWrap = Regex("(\\p{L})-[ \\t]*\\n[ \\t]*(\\p{Ll})")
    private val blankRun = Regex("\\n{3,}")
    private val spaceRun = Regex("[ \\t]{2,}")
    private val sentenceEnd = Regex("[.!?:;\"'”’)\\]]\\s*$")

    fun tidy(raw: String): String {
        if (raw.isBlank()) return ""

        var text = raw.replace("\r\n", "\n").replace('\r', '\n')

        // "inter-\nnational" -> "international". Only when a lowercase letter
        // follows, because a real hyphenated line break before a capital is
        // more likely two words.
        text = hyphenWrap.replace(text) { match -> match.groupValues[1] + match.groupValues[2] }

        val lines = text.split('\n').map { it.trim() }
        val kept = ArrayList<String>(lines.size)
        for (line in lines) {
            if (line.isEmpty()) {
                // Keep paragraph breaks, but never two in a row.
                if (kept.isNotEmpty() && kept.last().isNotEmpty()) kept.add("")
                continue
            }
            if (isNoise(line)) continue
            if (kept.isNotEmpty() && kept.last() == line) continue
            kept.add(line)
        }

        val merged = mergeWrapped(kept)
        return merged
            .joinToString("\n")
            .replace(spaceRun, " ")
            .replace(blankRun, "\n\n")
            .trim()
    }

    /**
     * A line that is nearly all punctuation, or one or two stray characters, is
     * almost always a recognition artefact rather than content.
     */
    private fun isNoise(line: String): Boolean {
        val meaningful = line.count { it.isLetterOrDigit() }
        if (meaningful == 0) return true
        val ratio = meaningful.toFloat() / line.length
        return ratio < 0.4f && line.length <= 6
    }

    /**
     * Joins a line to the next when the first clearly does not end a sentence
     * and the next clearly continues it. A line ending in punctuation starts a
     * new paragraph, which is what makes headings and list items survive.
     */
    private fun mergeWrapped(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        val buffer = StringBuilder()

        fun flush() {
            if (buffer.isNotEmpty()) {
                out.add(buffer.toString().trim())
                buffer.clear()
            }
        }

        for (line in lines) {
            if (line.isEmpty()) {
                flush()
                if (out.isNotEmpty() && out.last().isNotEmpty()) out.add("")
                continue
            }

            if (buffer.isEmpty()) {
                buffer.append(line)
                continue
            }

            val previous = buffer.toString()
            val continues = !sentenceEnd.containsMatchIn(previous) &&
                line.first().isLowerCase() &&
                previous.length > 24

            if (continues) {
                buffer.append(' ').append(line)
            } else {
                flush()
                buffer.append(line)
            }
        }
        flush()

        // Drop a trailing blank paragraph marker.
        while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.lastIndex)
        return out
    }
}
