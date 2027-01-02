package dev.yuxinqiao.kumone.ui

import android.icu.text.Transliterator
import java.text.Normalizer
import java.util.Locale

/**
 * 歌单/专辑内搜索匹配 (iOS TrackSearchMatcher, 2026-12-27): 原文
 * (歌名/歌手/专辑) 之外支持拼音首字母和全拼——「孤独患者」打
 * gdhz、g、guduhuanzhe 都能搜出来。
 *
 * Shared API for every in-playlist search (本地歌单 / 平台歌单 /
 * 专辑 / 添加歌曲…):
 * - [matches] with a field list, or the vararg overload.
 * - [pinyinKeys] if a caller needs the raw 首字母/全拼 keys.
 *
 * No new dependency: 汉字转拼音走系统 ICU
 * ([Transliterator] "Han-Latin", minSdk 26 已覆盖), 结果按字段
 * 文本缓存, 逐键过滤不重复转写。ICU 不可用时退化为原文匹配,
 * 绝不崩。
 */
object TrackSearchMatcher {

    /**
     * True when [query] matches any of [fields]: 原文包含
     * (大小写/声调不敏感, 照 iOS localizedStandardContains),
     * 或纯字母数字查询命中某字段的拼音首字母串/全拼串。
     * 空查询恒真 (未搜索 = 不过滤)。
     */
    fun matches(query: String, fields: Iterable<String>): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val foldedQuery = fold(trimmed)
        if (fields.any { fold(it).contains(foldedQuery) }) return true
        // 拼音只认字母数字查询 (中文查询走上面的原文匹配; 带
        // 空格/标点的查询照 iOS 不走拼音, 免得误命中)。
        val latin = trimmed.lowercase(Locale.ROOT).filter {
            it in 'a'..'z' || it in '0'..'9'
        }
        if (latin.isEmpty() || latin.length != trimmed.length) {
            return false
        }
        return fields.any { field ->
            val (initials, full) = pinyinKeys(field)
            initials.contains(latin) || full.contains(latin)
        }
    }

    /** Vararg convenience: `matches(query, track.title, track.artists, track.album)`. */
    fun matches(query: String, vararg fields: String): Boolean =
        matches(query, fields.asIterable())

    /**
     * (首字母串, 全拼串) for one field, e.g. 「孤独患者」→
     * ("gdhz", "guduhuanzhe"); 原文里的拉丁词/数字原样并入
     * (「Love 故事」→ "lgs" / "lovegushi")。Cached (LRU 上限
     * [MAX_CACHE_ENTRIES]); filtering runs per keystroke.
     */
    fun pinyinKeys(text: String): Pair<String, String> {
        synchronized(cache) {
            cache[text]?.let { return it }
        }
        val keys = computePinyinKeys(text)
        synchronized(cache) {
            cache[text] = keys
        }
        return keys
    }

    /** Drop the cached keys (tests / memory pressure); matching rebuilds them. */
    fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    // -----------------------------------------------------------------
    // Internals
    // -----------------------------------------------------------------

    private const val MAX_CACHE_ENTRIES = 4096

    /** Access-order LRU; guarded by its own monitor. */
    private val cache =
        object : LinkedHashMap<String, Pair<String, String>>(256, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Pair<String, String>>,
            ): Boolean = size > MAX_CACHE_ENTRIES
        }

    /**
     * System ICU Han→Latin (拼音带声调, 每字一段), created once.
     * "Latin-ASCII" then strips tone marks (gū→gu, nǚ→nu); if a
     * device rejects the chain, plain "Han-Latin" + [fold] does
     * the same job. Null = ICU unavailable, 原文匹配 only.
     * Transliterator is not thread-safe: every use is synchronized
     * on the instance.
     */
    private val transliterator: Transliterator? by lazy {
        runCatching {
            Transliterator.getInstance("Han-Latin; Latin-ASCII")
        }.recoverCatching {
            Transliterator.getInstance("Han-Latin")
        }.getOrNull()
    }

    private fun computePinyinKeys(text: String): Pair<String, String> {
        val latin = transliterator?.let { engine ->
            runCatching {
                synchronized(engine) { engine.transliterate(text) }
            }.getOrNull()
        } ?: text
        // 去声调后按非字母数字切段: 每段首字母即首字母串,
        // 段拼接即全拼串 (照 iOS CFStringTransform 的切法)。
        val initials = StringBuilder()
        val full = StringBuilder()
        for (token in fold(latin).split(NON_ALNUM)) {
            if (token.isEmpty()) continue
            initials.append(token.first())
            full.append(token)
        }
        return initials.toString() to full.toString()
    }

    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val COMBINING_MARKS = Regex("\\p{Mn}+")

    /** Lowercase + strip diacritics (ū→u, é→e); 汉字原样保留。 */
    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
}
