package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.bool
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.int
import com.yoruc.mangacracker.core.long
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Sign-in for iwara.tv with the user's own account. The password is sent to the site once and never kept: the site
 * answers with a token, which is what is saved (Settings, this device only). Requests then carry a short-lived access
 * token made from it.
 */
object IwaraLogin {
    private const val API = "https://api.iwara.tv"
    @Volatile private var access = ""
    @Volatile private var accessAt = 0L

    val signedIn: Boolean get() = Repo.settings.value.iwaraToken.isNotBlank()
    val user: String get() = Repo.settings.value.iwaraUser

    private suspend fun post(path: String, body: String, bearer: String = ""): Pair<Int, JsonElement?> = withContext(Dispatchers.IO) {
        val head = mapOf("Accept" to "application/json") + (if (bearer.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $bearer"))
        val req = Http.request("$API$path", head).newBuilder().post(body.toRequestBody("application/json".toMediaType())).build()
        Http.client.newCall(req).execute().use { r -> r.code to runCatching { Http.json.parseToJsonElement(r.body?.string().orEmpty()) }.getOrNull() }
    }

    private fun why(code: Int, j: JsonElement?): String = when (val m = j.str("message")) {
        "errors.invalidLogin", "errors.invalidPassword", "errors.userNotFound" -> "Wrong e-mail or password"
        "errors.tooManyRequests" -> "Iwara says: too many tries. Wait a few minutes."
        "errors.emailNotVerified", "errors.pendingVerification" -> "Iwara says: confirm your e-mail first (the link it sent you)"
        "" -> "Iwara answered $code"
        else -> "Iwara says: " + m.removePrefix("errors.")
    }

    /** Signs in; "" when it worked, else what went wrong in plain words. */
    suspend fun signIn(email: String, password: String): String {
        if (email.isBlank() || password.isEmpty()) return "Type your Iwara e-mail and password"
        val (code, j) = runCatching { post("/user/login", buildJsonObject { put("email", email.trim()); put("password", password) }.toString()) }
            .getOrElse { return "Couldn't reach Iwara: ${it.message}" }
        val token = j.str("token")
        if (code !in 200..299 || token.isEmpty()) return why(code, j)
        Repo.updateSettings { it.copy(iwaraUser = email.trim(), iwaraToken = token) }
        access = ""; accessAt = 0L
        return if (accessToken() != null) "" else "Signed in, but Iwara gave no access token. Try again in a minute."
    }

    fun signOut() {
        access = ""; accessAt = 0L
        Repo.updateSettings { it.copy(iwaraUser = "", iwaraToken = "") }
    }

    /** The access token for requests (asked again every 30 minutes, or when [fresh]); null when signed out. */
    suspend fun accessToken(fresh: Boolean = false): String? {
        val token = Repo.settings.value.iwaraToken.ifBlank { return null }
        if (!fresh && access.isNotEmpty() && System.currentTimeMillis() - accessAt < 30 * 60_000L) return access
        val (code, j) = runCatching { post("/user/token", "{}", token) }.getOrElse { return access.ifEmpty { null } }
        val a = j.str("accessToken")
        if (a.isNotEmpty()) { access = a; accessAt = System.currentTimeMillis(); return a }
        // the saved sign-in ran out (or was withdrawn on the site)
        if (code == 401 || code == 403) { access = ""; Repo.updateSettings { it.copy(iwaraToken = "") } }
        return null
    }

    suspend fun headers(fresh: Boolean = false): Map<String, String> = accessToken(fresh)?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
}

/**
 * iwara.tv: HMVs, MMD dances and other 3D videos, read from the site's own open JSON API (api.iwara.tv).
 * Latest / Popular show the videos tagged "hmv"; a search or another tag covers the whole site.
 * The API hands out the 360p file to plain requests; whatever sizes it lists are used, best first.
 * Private videos, external embeds and videos the site is still preparing are left out.
 */
object IwaraSource : VideoSource {
    override val id = "iwara"
    override val name = "Iwara"
    override val baseUrl = "https://www.iwara.tv"
    override val blurb = "iwara.tv · HMVs, MMD & 3D · MP4 (sign-in: Settings › Logins)"
    override val color = 0xFF1ABC9CL
    override val titleFirst get() = true

    private const val API = "https://api.iwara.tv"
    private const val LIMIT = 32
    private val pace = Pace(700)

    /** Tag ids naming minors (on top of the app's own list): a part of the id is enough ("oppai_loli"). */
    private val MINOR = Regex("(^|_)(loli|lolis|lolita|lolicon|lolidom|shota|shotacon|toddler|toddlercon|child|children|kid|kids|kodomo|youjo|elementary\\w*|preschool\\w*|underage)(_|$)")
    private fun minorTag(t: String) = MINOR.containsMatchIn(t.lowercase()) || VideoSafety.badTag(t)

    private suspend fun api(path: String): JsonElement = pace.run {
        var (code, body) = Http.getRaw("$API/$path", mapOf("Accept" to "application/json") + IwaraLogin.headers())
        if (code == 401 && IwaraLogin.signedIn) {
            val h = IwaraLogin.headers(fresh = true)
            val again = Http.getRaw("$API/$path", mapOf("Accept" to "application/json") + h)
            code = again.first; body = again.second
        }
        val j = runCatching { Http.json.parseToJsonElement(body) }.getOrNull()
        if (code !in 200..299) throw SourceException(when {
            code == 404 -> "Iwara has no such video (removed or private)"
            code == 401 || code == 403 -> if (IwaraLogin.signedIn) "Iwara refuses this for your account" else "Iwara wants you signed in for this: Settings › Logins › Iwara"
            else -> "Iwara answered $code" + j.str("message").removePrefix("errors.").let { if (it.isEmpty()) "" else " ($it)" }
        })
        j ?: throw SourceException("Iwara sent an answer the app can't read")
    }

    private fun shortViews(n: Long): String = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1e6)
        n >= 1_000 -> "%.0fK".format(n / 1e3)
        n > 0 -> n.toString()
        else -> ""
    }

    private fun toRef(v: JsonElement?): VideoRef? {
        val vid = v.str("id").ifEmpty { return null }
        val file = v["file"] ?: return null // an external embed (YouTube ...) has no file
        if (v.bool("private") || v.str("embedUrl").isNotEmpty()) return null
        val tags = v["tags"].arr.map { it.str("id") }.filter { it.isNotEmpty() }
        if (tags.any { minorTag(it) }) return null
        val fid = file.str("id")
        val custom = v["customThumbnail"]
        val first = "https://i.iwara.tv/image/thumbnail/$fid/thumbnail-%02d.jpg".format(v.int("thumbnail"))
        val cover = custom?.let { "https://i.iwara.tv/image/thumbnail/${it.str("id")}/${it.str("name")}" }?.takeIf { custom.str("id").isNotEmpty() } ?: first
        val slug = v.str("slug")
        val r = VideoRef(
            source = id, id = vid, title = v.str("title").trim().ifEmpty { "Untitled" },
            url = "$baseUrl/video/$vid" + (if (slug.isEmpty()) "" else "/$slug"),
            series = v["user"].str("name").ifEmpty { v["user"].str("username") },
            cover = cover, altCovers = listOf(first, "https://i.iwara.tv/image/thumbnail/$fid/thumbnail-00.jpg").distinct().filter { it != cover },
            duration = file.long("duration").takeIf { it > 0 }?.let { clock(it) }.orEmpty(),
            views = shortViews(v.long("numViews")), tags = tags,
        )
        return r.takeUnless { VideoSafety.blocked(it) }
    }

    /** A page of a list ([page] from 1). "count" is only ever one more than what was read so far when more follows. */
    private suspend fun list(path: String, page: Int): VideoPage {
        val j = api("$path&page=${page - 1}&limit=$LIMIT")
        val got = j["results"].arr
        return VideoPage(got.mapNotNull { toRef(it) }, j.long("count") > (page - 1L) * LIMIT + got.size && got.isNotEmpty())
    }

    override suspend fun latest(page: Int) = list("videos?sort=date&rating=ecchi&tags=hmv", page)
    override suspend fun popular(page: Int) = list("videos?sort=trending&rating=ecchi&tags=hmv", page)

    private val TAGS = ("hmv pmv fap_hero cock_hero dance r18 sex blender koikatsu honey_select vr 2d genshin_impact honkai_star_rail " +
        "zenless_zone_zero wuthering_waves blue_archive hololive virtual_youtuber vocaloid hatsune_miku touhou idolmaster kantai_collection " +
        "azur_lane fate_grand_order arknights goddess_of_victory_nikke punishing_gray_raven overwatch nier_automata final_fantasy " +
        "stellar_blade resident_evil dead_or_alive league_of_legends big_breasts creampie blowjob anal paizuri cowgirl ahegao pov " +
        "uncensored yuri futanari tentacles ntr milf stockings pantyhose bunny_girl maid nurse swimsuit elf glasses").split(' ')
    private val UPPER = setOf("hmv", "pmv", "vr", "ntr", "pov", "milf", "r18", "2d")

    override suspend fun genres(): List<Tag> = TAGS.map { Tag(it, if (it in UPPER) it.uppercase() else it.replace('_', ' '), "Tag") }

    /** The uploader named [name] (their page lists by user id). */
    private suspend fun userId(name: String): String? {
        val want = name.trim().lowercase()
        val users = runCatching { api("search?type=users&query=${name.trim().urlEncode()}&page=0").get("results").arr }.getOrNull().orEmpty()
        return (users.firstOrNull { it.str("name").lowercase() == want || it.str("username").lowercase() == want } ?: users.firstOrNull())?.str("id")?.ifEmpty { null }
    }

    /**
     * Words search the whole site; tags alone list the videos that have all of them. An uploader = their videos.
     * Tags to leave out are applied here (every list item names its tags).
     */
    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        val out = q.exclude.map { it.id }.toSet()
        val tags = q.include.map { it.id }.filter { it.isNotEmpty() && !minorTag(it) }
        val found = when {
            q.artist.isNotBlank() -> userId(q.artist)?.let { list("videos?sort=date&rating=all&user=$it", page) } ?: VideoPage(emptyList(), false)
            q.text.isNotBlank() -> {
                if (VideoSafety.badText(q.text)) return VideoPage(emptyList(), false)
                val p = list("search?type=videos&query=${q.text.trim().urlEncode()}", page)
                if (tags.isEmpty()) p else p.copy(items = p.items.filter { r -> tags.all { it in r.tags } })
            }
            tags.isNotEmpty() -> list("videos?sort=date&rating=all&tags=${tags.joinToString(",") { it.urlEncode() }}", page)
            else -> latest(page)
        }
        return if (out.isEmpty()) found else found.copy(items = found.items.filter { r -> r.tags.none { it in out } })
    }

    private val SIZES = listOf("Source", "1080", "720", "540", "360")

    override suspend fun details(ref: VideoRef): VideoDetails {
        val v = api("video/${ref.id}")
        val me = toRef(v) ?: throw SourceException("This video is hidden")
        val fileUrl = v.str("fileUrl").ifEmpty { throw SourceException("Iwara gives no file for this video") }
        // the list of sizes the site offers this request, as it is (best first); "preview" is only a teaser
        val files = pace.run { Http.getJson(fileUrl, IwaraLogin.headers()) }.arr
        val pick = SIZES.firstNotNullOfOrNull { s -> files.firstOrNull { it.str("name") == s } }
            ?: files.firstOrNull { it.str("name") != "preview" && it.str("type").startsWith("video") }
            ?: throw SourceException("Iwara is still preparing this video. Try again later.")
        val src = pick["src"].str("view").ifEmpty { pick["src"].str("download") }.let { if (it.startsWith("//")) "https:$it" else it }
        if (src.isEmpty()) throw SourceException("Iwara gives no file for this video")
        val uid = v["user"].str("id")
        val more = if (uid.isEmpty()) emptyList() else runCatching { list("videos?sort=date&rating=all&user=$uid", 1).items }.getOrDefault(emptyList())
        val mine = ref.copy(title = me.title, url = me.url, series = me.series, cover = ref.cover.ifEmpty { me.cover },
            altCovers = (ref.altCovers + me.cover + me.altCovers).distinct().filter { it.isNotEmpty() && it != ref.cover },
            duration = me.duration.ifEmpty { ref.duration }, views = me.views, tags = me.tags)
        val d = VideoDetails(
            ref = mine,
            stream = VideoStream(src, if (pick.str("type").contains("webm")) "webm" else "mp4"),
            episodes = listOf(mine) + more.filter { it.id != mine.id },
            tags = me.tags,
            description = v.str("body").trim(),
        )
        VideoSafety.check(d)
        return d
    }

    /** "More like this" = the uploader's other videos. */
    override suspend fun series(ref: VideoRef): List<VideoRef> = details(ref).episodes
}
