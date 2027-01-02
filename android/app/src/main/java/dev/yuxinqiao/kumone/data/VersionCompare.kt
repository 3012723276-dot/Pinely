package dev.yuxinqiao.kumone.data

/**
 * Semantic app-version comparison for the update check.
 *
 * The old check was `latest != installed`, so any difference counted
 * as an update: an internal Beta11 build compared against an older
 * published android-v tag (or an older Beta tag) prompted a
 * "downgrade update", and an iOS v* tag could do the same. Compare
 * properly instead:
 *
 * - Tag prefixes (`android-v`, `downstream-v`, `v`) are stripped.
 *   Callers gate on the release actually carrying a valid Android
 *   APK asset (shared formal v* page or legacy android-v* page), so
 *   iOS-only releases are never compared against the Android build.
 * - The numeric base compares segment by segment (missing = 0), so
 *   0.1.10 > 0.1.9 and 0.1.1 == 0.1.1.0.
 * - A release outranks its own prereleases (0.1.1 > 0.1.1-Beta11),
 *   and prerelease identifiers compare chunk-wise with numbers by
 *   value (Beta11 > Beta5, Beta2 > Alpha9). An internal Beta build
 *   therefore never "updates" to an older or equal tag, while the
 *   eventual 0.1.1 release still prompts Beta11 users.
 * - Build metadata (`+...`) is ignored. An unparseable version
 *   (no numeric base) ranks below any parseable one, and two
 *   unparseable versions compare equal — never prompt on garbage.
 *
 * Returns negative / zero / positive like [Comparable.compareTo].
 */
internal fun compareAppVersions(a: String, b: String): Int {
    val left = parseAppVersion(a)
    val right = parseAppVersion(b)
    if (left == null || right == null) {
        return when {
            left == right -> 0
            left == null -> -1
            else -> 1
        }
    }
    val baseSize = maxOf(left.base.size, right.base.size)
    for (index in 0 until baseSize) {
        val cmp = left.base.getOrElse(index) { 0 }
            .compareTo(right.base.getOrElse(index) { 0 })
        if (cmp != 0) return cmp
    }
    val leftPre = left.prerelease
    val rightPre = right.prerelease
    if (leftPre == null || rightPre == null) {
        // Release > prerelease of the same base.
        return when {
            leftPre == rightPre -> 0
            leftPre == null -> 1
            else -> -1
        }
    }
    val chunkCount = maxOf(leftPre.size, rightPre.size)
    for (index in 0 until chunkCount) {
        val l = leftPre.getOrNull(index) ?: return -1
        val r = rightPre.getOrNull(index) ?: return 1
        val cmp = comparePrereleaseChunk(l, r)
        if (cmp != 0) return cmp
    }
    return 0
}

private class ParsedAppVersion(
    val base: List<Int>,
    /** Alpha/numeric chunks, e.g. Beta11 -> ["beta", "11"]. */
    val prerelease: List<String>?,
)

private fun parseAppVersion(raw: String): ParsedAppVersion? {
    var text = raw.trim().substringBefore('+')
    val lower = text.lowercase()
    for (prefix in listOf("android-v", "downstream-v", "v")) {
        if (lower.startsWith(prefix)) {
            text = text.substring(prefix.length)
            break
        }
    }
    if (text.isEmpty()) return null
    val baseText = text.substringBefore('-')
    val base = baseText.split('.').map { segment ->
        segment.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    }
    if (base.isEmpty()) return null
    val prereleaseText = text.substringAfter('-', "")
    // "0.1.1-" 有横线没 prerelease 是坏版本, 不能当正式版
    // (正式版 > 同基线 prerelease, 误判会让公告/更新定向错)。
    if ('-' in text && prereleaseText.isBlank()) return null
    val prerelease = if (prereleaseText.isEmpty()) {
        null
    } else {
        // "Beta11" / "beta.11" / "rc-2" all chunk the same way.
        Regex("""\d+|\D+""").findAll(prereleaseText)
            .map { it.value.trim('.', '-', '_').lowercase() }
            .filter { it.isNotEmpty() }
            .toList()
            .ifEmpty { null }
    }
    return ParsedAppVersion(base, prerelease)
}

private fun comparePrereleaseChunk(a: String, b: String): Int {
    val aNumber = a.toLongOrNull()
    val bNumber = b.toLongOrNull()
    return when {
        aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
        // Semver: numeric identifiers rank below alphanumeric ones.
        aNumber != null -> -1
        bNumber != null -> 1
        else -> a.compareTo(b)
    }
}
