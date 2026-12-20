package com.example.vr180.source

/** Resolution tag at the end of a filename: e.g. trip_8K.mp4 and trip_5.7K.mp4 are grouped as two versions of the same video. */
private val TAG = Regex("""^(.*?)[_\-. ](8k|6k|5\.7k|4k)$""", RegexOption.IGNORE_CASE)

/** Version label for a file without a tag. */
const val ORIGINAL_LABEL = "原檔"

// Untagged originals are usually the masters with the best quality, so they come first; they fall back automatically if they cannot be decoded
private val RANK = mapOf(ORIGINAL_LABEL to 5, "8k" to 4, "6k" to 3, "5.7k" to 2, "4k" to 1)

/** Filename (without extension) to (base name, version label). Labels are uppercase resolution tags; a file without a tag gets [ORIGINAL_LABEL]. */
fun parseVariant(stem: String): Pair<String, String> {
    val m = TAG.matchEntire(stem) ?: return stem to ORIGINAL_LABEL
    return m.groupValues[1] to m.groupValues[2].uppercase()
}

/** Playback priority of version labels; higher numbers play first. */
fun variantRank(label: String): Int = RANK[label.lowercase()] ?: 0
