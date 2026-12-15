// Ting55.kt v1.9.7 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-14T16:18:00+08:00
// updated: 2026-12-16T00:08:10+08:00
// desc: 首屏补充同页最新作品，按收费起点逐本筛除付费及试听书。

package net.tech30.pplayer

import android.net.Uri
import android.text.Html
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import org.json.JSONObject

data class OnlineEpisode(val bookId: Int, val number: Int, val bookTitle: String? = null)

object Ting55 {
    data class Book(val id: Int, val title: String)
    data class Category(val id: Int, val title: String)
    data class Catalog(val books: List<Book>, val hasNextPage: Boolean)

    class SiteException(
        val messageRes: Int,
        val retryable: Boolean = false,
        val cooldownMs: Long = 0,
    ) : IOException()

    /**
     * 将服务器错误转换为供播放和缓存处理的站点异常。
     * @param connection 已收到响应的连接
     * @param status HTTP 状态码
     * @return 含用户提示、重试许可及限流冷却时长的异常
     */
    fun responseError(connection: HttpURLConnection, status: Int): SiteException = when (status) {
        403 -> SiteException(R.string.online_forbidden, cooldownMs = 60_000)
        429 -> {
            val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull()
            val delay = seconds?.coerceIn(0, Long.MAX_VALUE / 1_000)?.times(1_000)
                ?: (connection.getHeaderFieldDate("Retry-After", 0) - System.currentTimeMillis())
            SiteException(R.string.online_rate_limited, cooldownMs = delay.coerceAtLeast(60_000))
        }
        else -> SiteException(R.string.online_unavailable, retryable = status == 408 || status in 500..599)
    }

    private const val BASE = "https://ting55.com"
    const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val anchors = Regex("""<a\b([^>]*)>(.*?)</a\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val metaTags = Regex("""<meta\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val attributes = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val categoryPath = Regex("""/category/(\d+)""")
    private val bookPath = Regex("""/book/(\d+)""")
    private val episodePath = Regex("""/book/(\d+)-(\d+)""")
    private val sidebar = Regex("""<(?:div|aside)\s+class=["']right(?:\s|["'])""", RegexOption.IGNORE_CASE)

    private val playlist = Regex("""<div\s+class=["']plist["'][^>]*>(.*?)</div\s*>""", anchors.options)
    private var nextCheck = 0L
    private val decisions = linkedMapOf<Int, Pair<Long, Boolean>>()

    /**
     * 读取章节页元数据。收费起点对整本书生效，试听首章也可能有非零起点。
     * @param path 同站章节路径
     * @return 按名称索引的元数据
     * @throws IOException 网络失败或站点限制访问
     */
    private fun metadata(path: String) = metaTags.findAll(request(path)).mapNotNull { tag ->
        val fields = attrs(tag.groupValues[1])
        val name = fields["name"] ?: return@mapNotNull null
        name to fields["content"].orEmpty()
    }.toMap()

    /**
     * 仅认可书号、章号均匹配且收费起点明确为零的作品，短时记忆判定结果。
     * @param id 书号
     * @return 可确认为免费时返回 true
     * @throws IOException 站点限制或连接失败
     * @throws InterruptedException 等待核验时取消了浏览
     */
    @Synchronized private fun freeBook(id: Int): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(decisions) {
            decisions[id]?.let { if (now - it.first < 300_000) return it.second }
        }
        val wait = nextCheck - now
        if (wait > 0) Thread.sleep(wait)
        nextCheck = android.os.SystemClock.elapsedRealtime() + 1000
        val fields = metadata("/book/$id-1")
        if (fields["_b"] != id.toString() || fields["_cp"] != "1") return false
        val payment = fields["_p"] ?: return false
        val free = payment == "0"
        synchronized(decisions) {
            decisions[id] = now to free
            if (decisions.size > 256) decisions.remove(decisions.keys.first())
        }
        return free
    }

    /**
     * 读取首页导航中的分类。
     * @return 按站点导航顺序排列的分类
     */
    fun categories(): List<Category> {
        val results = linkedMapOf<Int, Category>()
        for (link in anchors.findAll(request("/"))) {
            val path = linkPath(attrs(link.groupValues[1])["href"]) ?: continue
            val id = categoryPath.matchEntire(path)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val title = plain(link.groupValues[2])
            if (title.isNotBlank() && id !in results) results[id] = Category(id, title)
        }
        return results.values.toList().ifEmpty { throw SiteException(R.string.online_changed) }
    }

    /**
     * 按指定入口加载一页作品，推荐首页先核验同页最新榜前三名，再按来源顺序逐本核对收费起点。
     * @param category 分类，搜索和推荐时为 null
     * @param ranked 分类是否按人气排行
     * @param query 书名、作者或播音员查询词
     * @param page 从 1 开始的页码
     * @param preview 已通过核验的部分书目回调，在后台线程调用
     * @return 去重后的免费作品与下一页标记
     * @throws IOException 目录读取失败、被限流或核验全部失败
     * @throws InterruptedException 当前页面被取消
     */
    fun catalog(category: Category?, ranked: Boolean, query: String, page: Int, preview: (Catalog) -> Unit): Catalog {
        val section = when {
            query.isNotBlank() -> "/search/${Uri.encode(query)}"
            category != null -> "/${if (ranked) "paihang" else "category"}/${category.id}"
            else -> "/tuijian"
        }
        val path = if (page == 1) section else "$section/page/$page"
        val html = request(path)
        val main = html.take(sidebar.find(html)?.range?.first ?: html.length)
        val books = linkedMapOf<Int, Book>()
        // 站点精选可能整页都是试听书，仅在推荐首页补入同页最新榜前三名。
        val latest = if (section == "/tuijian" && page == 1) {
            Regex("""<h3>\s*最新有声小说\s*</h3>\s*<ol>(.*?)</ol>""", anchors.options)
                .find(html, main.length)?.groupValues?.get(1).orEmpty()
        } else ""
        var hasNext = false
        val nextPath = Uri.decode("$section/page/${page + 1}")
        for (link in anchors.findAll(latest).take(3) + anchors.findAll(main)) {
            val properties = attrs(link.groupValues[1])
            val href = linkPath(properties["href"]) ?: continue
            if (Uri.decode(href) == nextPath) hasNext = true
            val id = bookPath.matchEntire(href)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val title = plain(properties["title"].orEmpty()).ifBlank { plain(link.groupValues[2]) }
            if (title.isNotBlank() && id !in books) books[id] = Book(id, title)
        }
        if (books.isEmpty() && query.isBlank()) throw SiteException(R.string.online_changed)
        val accepted = mutableListOf<Book>()
        for (book in books.values) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (freeBook(book.id)) {
                accepted.add(book)
                preview(Catalog(accepted.toList(), hasNext))
            }
        }
        return Catalog(accepted, hasNext)
    }

    /**
     * 从作品页读取章节编号。
     * @param book 目标作品
     * @return 按章节编号排列的免费播放标识
     * @throws IOException 请求失败、目录异常或存在非免费章节
     */
    fun episodes(book: Book): List<OnlineEpisode> {
        val body = playlist.find(request("/book/${book.id}"))?.groupValues?.get(1)
            ?: throw SiteException(R.string.online_changed)
        val result = anchors.findAll(body).mapNotNull { link ->
            val path = linkPath(attrs(link.groupValues[1])["href"]) ?: return@mapNotNull null
            val match = episodePath.matchEntire(path) ?: return@mapNotNull null
            val number = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (match.groupValues[1].toIntOrNull() != book.id || number <= 0) return@mapNotNull null
            if ("f" !in attrs(link.groupValues[1])["class"].orEmpty().split(Regex("""\s+"""))) {
                synchronized(decisions) { decisions.remove(book.id) }
                throw SiteException(R.string.online_restricted)
            }
            OnlineEpisode(book.id, number, book.title)
        }.distinct().sortedBy { it.number }.toList()
        return result.ifEmpty { throw SiteException(R.string.online_changed) }
    }

    /**
     * 按站点公开播放流程解析当前章节的 HTTPS 音频地址。
     * @param episode 章节标识
     * @return 供 MediaPlayer 使用的流地址
     * @throws IOException 网络失败、章节不可公开播放或站点响应无法识别时
     * @throws org.json.JSONException 播放响应不是有效的 JSON
     */
    fun resolve(episode: OnlineEpisode): Uri {
        val path = "/book/${episode.bookId}-${episode.number}"
        val meta = metadata(path)
        if (meta["_b"] != episode.bookId.toString() || meta["_cp"] != episode.number.toString()) {
            throw SiteException(R.string.online_changed)
        }
        val payment = meta["_p"] ?: throw SiteException(R.string.online_changed)
        if (payment != "0") throw SiteException(R.string.online_restricted)
        val token = meta["_c"]?.takeIf { it.isNotBlank() } ?: throw SiteException(R.string.online_changed)
        val mode = meta["_l"] ?: throw SiteException(R.string.online_changed)
        val response = JSONObject(request(
            "/nlinka",
            "bookId=${episode.bookId}&isPay=0&page=${episode.number}",
            mapOf("Referer" to "$BASE$path", "Origin" to BASE, "X-Requested-With" to "XMLHttpRequest",
                "xt" to token, "l" to mode),
        ))
        if (response.optString("status") == "-1") throw SiteException(R.string.online_restricted)
        val direct = response.optString("ourl").takeUnless { it.isBlank() || it == "null" }
        val fallback = response.optString("url").takeUnless { it.isBlank() || it == "null" }
        val address = direct ?: fallback ?: throw SiteException(R.string.online_unavailable)
        val url = URL(URL(BASE), address)
        val host = url.host.lowercase(Locale.ROOT)
        if (url.protocol !in setOf("http", "https") || url.userInfo != null || url.port !in setOf(-1, 80, 443) ||
            listOf("ting55.com", "xmcdn.com", "wting.info").none { host == it || host.endsWith(".$it") }) {
            throw SiteException(R.string.online_unavailable)
        }
        val secure = Uri.Builder().scheme("https").encodedAuthority(host).encodedPath(url.path).encodedQuery(url.query)
        if (direct == null) secure.appendQueryParameter("v", System.currentTimeMillis().toString())
        return secure.build()
    }

    /**
     * 请求站点并限制响应大小和等待时间。
     * @param path 同站点的请求路径
     * @param body 可选的表单正文
     * @param headers 播放请求需要的网页上下文
     * @return UTF-8 响应正文
     */
    private fun request(path: String, body: String? = null, headers: Map<String, String> = emptyMap()): String {
        val connection = URL("$BASE$path").openConnection() as HttpURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", if (body == null) "text/html,application/xhtml+xml" else "application/json, */*")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw responseError(connection, status)
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val result = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw IOException("Request cancelled")
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (result.length + count > 1_000_000) throw SiteException(R.string.online_changed)
                    result.append(buffer, 0, count)
                }
                result.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 解析网页标签中的带引号属性。
     * @param raw 标签的属性文本
     * @return 以小写名称索引的属性表
     */
    private fun attrs(raw: String): Map<String, String> = attributes.findAll(raw).associate { match ->
        match.groupValues[1].lowercase(Locale.ROOT) to (match.groups[2]?.value ?: match.groupValues[3])
    }

    /**
     * 提取相对链接或站点自身的路径。
     * @param href 网页链接值
     * @return 站内路径，非站内链接为 null
     */
    private fun linkPath(href: String?): String? = when {
        href.isNullOrBlank() -> null
        href.startsWith("$BASE/") -> href.removePrefix(BASE)
        href.startsWith("/") && !href.startsWith("//") -> href
        else -> null
    }

    /**
     * 将网页标题转为界面文字。
     * @param markup 网页文本或带标记的标题
     * @return 解码实体后的纯文本
     */
    @Suppress("DEPRECATION")
    private fun plain(markup: String): String = Html.fromHtml(markup).toString().trim()
}
