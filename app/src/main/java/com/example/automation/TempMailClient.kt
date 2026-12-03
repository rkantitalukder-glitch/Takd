package com.example.automation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.pow

data class TempMailSession(
    val email: String,
    val token: String = "",
    val hiddenEmail: String = ""
)

/**
 * GrabMail.io API client:
 * - No authentication required for @grabmail.io public domains
 * - 60 req/min per IP limit
 * - Uses thread-local / mailbox-sticky proxy for mail requests ONLY
 * - Auto-rotates proxy on HTTP 429 rate limit or proxy transport errors
 */
class TempMailClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build(),
    val proxyPool: MailProxyPool = MailProxyPool()
) {
    enum class MailServiceFilter {
        ANY,
        META_ONLY,
        MUSE_ONLY
    }

    companion object {
        const val BASE_URL = "https://grabmail.io"
        const val PICKER_URL = "$BASE_URL/api/v1/picker"
        const val DOMAINS_FALLBACK_URL = "$BASE_URL/api/v1/domains"
        const val MAILBOX_URL = "$BASE_URL/api/v1/mailbox"
        const val MESSAGE_URL = "$BASE_URL/api/v1/message"

        private const val API_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

        private val DEFAULT_PUBLIC_DOMAINS = listOf(
            "grabmail.io",
            "mixozia.com",
            "linqmail.com"
        )
        private val HUMAN_FIRST_PARTS = listOf(
            "alex", "sarah", "emma", "liam", "noah", "olivia", "mia", "lucas",
            "ethan", "chloe", "daniel", "sophia", "grace", "mason", "hannah", "owen"
        )
        private val HUMAN_LAST_PARTS = listOf(
            "miller", "davis", "clark", "lewis", "walker", "hall", "allen", "young",
            "king", "wright", "scott", "green", "adams", "baker", "nelson", "carter"
        )
        private const val PICKER_CACHE_TTL_MS = 5 * 60_000L
        private const val DEFAULT_POLL_INTERVAL_MS = 1_100L
        private const val MUSE_LOGIN_CODE_GRACE_MS = 2_500L
        private const val MUSE_META_FALLBACK_GRACE_MS = 4_000L
        private const val MUSE_SIGNUP_CONFIRM_FALLBACK_MS = 25_000L
        private const val MAX_RETRIES = 4
        private val CONTEXTUAL_CODE_REGEX = Regex(
            "(?:code(?:\\s+is)?|otp|passcode|login\\s+code|sign[-\\s]?in\\s+code|one[-\\s]?time\\s+(?:code|passcode)|verification(?:\\s+code)?|confirm(?:ation)?(?:\\s+code)?|6[-\\s]?digit\\s+code(?:\\s+is)?|fb[-:\\s]|pin)[:\\s#-]*(\\d{6}|\\d{3}[\\s-]\\d{3})\\b",
            RegexOption.IGNORE_CASE
        )
        private val PREFIX_CODE_REGEX = Regex(
            "\\b(\\d{6}|\\d{3}[\\s-]\\d{3})\\s+is\\s+your\\s+(?:confirmation|verification|security|login|meta|muse|one[-\\s]?time)\\b",
            RegexOption.IGNORE_CASE
        )
        private val HEX_COLOR_REGEX = Regex("#[0-9a-f]{6}\\b", RegexOption.IGNORE_CASE)
        private val SIX_DIGIT_REGEX = Regex("\\b\\d{6}\\b")
        private val STYLE_TAG_REGEX = Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE)
        private val SCRIPT_TAG_REGEX = Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE)
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val NUMERIC_ENTITY_REGEX = Regex("&#(\\d+);")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val META_WORD_REGEX = Regex("\\bmeta\\b")
        private val MUSE_WORD_REGEX = Regex("\\bmuse\\b")
    }

    private val random = SecureRandom()
    private val usedEmailsInSession = LinkedHashSet<String>()
    private val grabMailDomainsCache = LinkedHashSet<String>()
    private val stateLock = Any()
    private var emailNonce = 0
    private var domainCursor = -1
    @Volatile
    private var lastPickerFetchAtMs = 0L

    fun setProxyEnabled(enabled: Boolean) {
        proxyPool.isEnabled = enabled
    }

    fun isProxyEnabled(): Boolean = proxyPool.isEnabled

    fun proxyCount(): Int = proxyPool.proxyCount

    private fun createRandomUsername(): String {
        val letters = "abcdefghijklmnopqrstuvwxyz"
        val nonce = synchronized(stateLock) {
            emailNonce = (emailNonce + 1) % 46656
            emailNonce
        }
        val first = HUMAN_FIRST_PARTS[random.nextInt(HUMAN_FIRST_PARTS.size)]
        val last = HUMAN_LAST_PARTS[random.nextInt(HUMAN_LAST_PARTS.size)]
        val num = 1000 + random.nextInt(9000)
        val suffix = letters[random.nextInt(letters.length)] + nonce.toString(36).padStart(2, '0')
        return "$first$last$num$suffix".lowercase()
    }

    private suspend fun interruptibleSleep(ms: Long, isAborted: () -> Boolean): Boolean {
        val endAt = System.currentTimeMillis() + ms.coerceAtLeast(0L)
        while (System.currentTimeMillis() < endAt) {
            if (isAborted()) return false
            val rem = endAt - System.currentTimeMillis()
            delay(min(100L, rem.coerceAtLeast(1L)))
        }
        return !isAborted()
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private suspend fun fetchJsonWithRetry(
        url: String,
        stickyKey: String? = null,
        maxRetries: Int = MAX_RETRIES,
        isAborted: () -> Boolean
    ): String {
        var lastError: Throwable? = null
        for (attempt in 0..maxRetries) {
            if (isAborted()) throw CancellationException("Aborted")
            try {
                val (httpClient, _) = proxyPool.clientForRequest(client, stickyKey)
                val bodyString = withContext(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url(url)
                        .get()
                        .header("Accept", "application/json")
                        .header("Cache-Control", "no-store")
                        .header("User-Agent", API_USER_AGENT)
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val code = resp.code
                        if (code == 429 || code == 502 || code == 503 || code == 529 || code == 407) {
                            val retryAfterSec = resp.header("Retry-After")?.toLongOrNull() ?: 0L
                            throw RateLimitHttpException(
                                code = code,
                                retryAfterMs = (retryAfterSec * 1000L).coerceIn(0L, 15_000L),
                                message = "HTTP $code from GrabMail API"
                            )
                        }
                        if (code in listOf(400, 401, 403, 404)) {
                            throw NonRetryableHttpException("HTTP $code ${resp.message} for $url")
                        }
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("HTTP $code ${resp.message} for $url")
                        }
                        resp.body?.string() ?: "{}"
                    }
                }
                return bodyString
            } catch (e: CancellationException) {
                throw e
            } catch (e: NonRetryableHttpException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                val rotated = if (proxyPool.isEnabled && proxyPool.proxyCount > 1) {
                    when {
                        e is RateLimitHttpException && e.code == 429 -> {
                            proxyPool.rotateStickyProxy(stickyKey, cooldownMs = 65_000L)
                            true
                        }
                        e is RateLimitHttpException || e is IOException -> {
                            proxyPool.rotateStickyProxy(stickyKey, cooldownMs = 30_000L)
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }

                if (attempt < maxRetries) {
                    val jitter = random.nextInt(180).toLong()
                    val backoff = when {
                        rotated -> 140L + jitter
                        e is RateLimitHttpException && e.code == 429 -> {
                            maxOf(e.retryAfterMs, (1200.0 * 2.0.pow(attempt.toDouble())).toLong() + jitter)
                        }
                        else -> 400L * (attempt + 1) + jitter
                    }
                    if (!interruptibleSleep(backoff, isAborted)) {
                        throw CancellationException("Aborted")
                    }
                }
            }
        }
        throw lastError ?: IllegalStateException("GrabMail request failed")
    }

    private fun parsePublicDomainsFromPicker(rawJson: String): List<String> {
        val out = LinkedHashSet<String>()
        val parsed = runCatching { JSONTokener(rawJson.trim()).nextValue() }.getOrNull()
        fun addDomainCandidate(candidate: String?) {
            val clean = candidate?.trim()?.lowercase()?.substringAfter('@').orEmpty()
            if (clean.contains('.') && !clean.contains(' ') && clean != "llsz.xyz") {
                out.add(clean)
            }
        }
        when (parsed) {
            is JSONObject -> {
                val arr = parsed.optJSONArray("free")
                    ?: parsed.optJSONArray("public")
                    ?: parsed.optJSONArray("domains")
                    ?: parsed.optJSONArray("data")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        addDomainCandidate(arr.optString(i))
                    }
                }
                addDomainCandidate(parsed.optString("domain"))
                addDomainCandidate(parsed.optString("address"))
            }
            is JSONArray -> {
                for (i in 0 until parsed.length()) {
                    addDomainCandidate(parsed.optString(i))
                }
            }
        }
        return out.toList()
    }

    suspend fun fetchPublicDomains(
        stickyKey: String? = null,
        forceRefresh: Boolean = false,
        isAborted: () -> Boolean = { false }
    ): List<String> {
        val now = System.currentTimeMillis()
        synchronized(stateLock) {
            if (!forceRefresh &&
                grabMailDomainsCache.isNotEmpty() &&
                now - lastPickerFetchAtMs < PICKER_CACHE_TTL_MS
            ) {
                return grabMailDomainsCache.toList()
            }
        }

        val fetched = runCatching {
            val raw = fetchJsonWithRetry(PICKER_URL, stickyKey = stickyKey, maxRetries = 2, isAborted = isAborted)
            parsePublicDomainsFromPicker(raw)
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            runCatching {
                val raw = fetchJsonWithRetry(DOMAINS_FALLBACK_URL, stickyKey = stickyKey, maxRetries = 1, isAborted = isAborted)
                parsePublicDomainsFromPicker(raw)
            }.getOrElse { err2 ->
                if (err2 is CancellationException) throw err2
                emptyList()
            }
        }

        val resolved = if (fetched.isNotEmpty()) fetched else DEFAULT_PUBLIC_DOMAINS
        synchronized(stateLock) {
            grabMailDomainsCache.clear()
            grabMailDomainsCache.addAll(resolved)
            lastPickerFetchAtMs = System.currentTimeMillis()
        }
        return resolved
    }

    private fun extractMailArray(rawJson: String): List<JSONObject> {
        val parsed = JSONTokener(rawJson.trim()).nextValue()
        val arr: JSONArray? = when (parsed) {
            is JSONArray -> parsed
            is JSONObject -> {
                parsed.optJSONArray("messages")
                    ?: parsed.optJSONArray("mail_list")
                    ?: parsed.optJSONArray("hydra:member")
                    ?: parsed.optJSONArray("mails")
                    ?: parsed.optJSONArray("list")
            }
            else -> null
        }
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(normalizeApiMailObject(it)) }
            }
        }
    }

    private fun normalizeApiMailObject(raw: JSONObject): JSONObject {
        val fromObj = raw.optJSONObject("from")
        val htmlArr = raw.optJSONArray("html")
        if (fromObj == null && htmlArr == null) return raw

        val copy = JSONObject(raw.toString())
        if (fromObj != null) {
            val addr = fromObj.optString("address", "")
            val name = fromObj.optString("name", "")
            if (addr.isNotBlank() && copy.optString("from_mail").isBlank()) {
                copy.put("from_mail", addr)
            }
            if (name.isNotBlank() && copy.optString("from_name").isBlank()) {
                copy.put("from_name", name)
            }
            copy.put("from", "$name <$addr>".trim())
            if (!copy.has("text") && copy.has("intro")) {
                copy.put("text", copy.optString("intro", ""))
            }
        }
        if (htmlArr != null) {
            val joinedHtml = (0 until htmlArr.length())
                .mapNotNull { idx -> htmlArr.optString(idx).takeIf { it.isNotBlank() } }
                .joinToString("\n")
            copy.put("html", joinedHtml)
        }
        return copy
    }

    private fun mailIdOf(obj: JSONObject): String? {
        val raw = obj.opt("id") ?: obj.opt("mail_id") ?: obj.opt("_id") ?: return null
        if (raw == JSONObject.NULL) return null
        val s = raw.toString().trim()
        return s.ifEmpty { null }
    }

    fun isTempMailDomain(email: String): Boolean {
        val domain = email.trim().substringAfter('@', "").lowercase()
        if (domain.isBlank()) return false
        val inCache = synchronized(stateLock) {
            grabMailDomainsCache.any { it.equals(domain, ignoreCase = true) }
        }
        return inCache || DEFAULT_PUBLIC_DOMAINS.any { it.equals(domain, ignoreCase = true) }
    }

    suspend fun generateRealTempMail(
        preferMailTm: Boolean = true,
        isAborted: () -> Boolean = { false }
    ): TempMailSession = generateRealTempMailForAttempt(attempt = 0, isAborted = isAborted)

    suspend fun generateRealTempMailForAttempt(
        attempt: Int,
        isAborted: () -> Boolean = { false }
    ): TempMailSession {
        if (isAborted()) throw CancellationException("Aborted")
        val domains = fetchPublicDomains(forceRefresh = attempt > 0, isAborted = isAborted)
        val startCursor = synchronized(stateLock) {
            domainCursor = if (domainCursor < 0) {
                Math.floorMod(attempt, domains.size)
            } else {
                (domainCursor + 1) % domains.size
            }
            domainCursor
        }

        var lastError: Throwable? = null
        for (i in domains.indices) {
            if (isAborted()) throw CancellationException("Aborted")
            val domain = domains[(startCursor + i) % domains.size]
            val email = synchronized(stateLock) {
                var candidate = "${createRandomUsername()}@$domain"
                var guard = 0
                while (usedEmailsInSession.contains(candidate.lowercase()) && guard < 12) {
                    candidate = "${createRandomUsername()}@$domain"
                    guard++
                }
                usedEmailsInSession.add(candidate.lowercase())
                candidate
            }
            try {
                val raw = fetchJsonWithRetry(
                    url = "$MAILBOX_URL?address=${enc(email)}",
                    stickyKey = email,
                    maxRetries = MAX_RETRIES,
                    isAborted = isAborted
                )
                val existingMails = extractMailArray(raw)
                if (existingMails.isNotEmpty() && i < domains.lastIndex) {
                    continue
                }
                return TempMailSession(email = email, token = "", hiddenEmail = "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Failed to initialize GrabMail inbox")
    }

    suspend fun generateRandomEmail(isAborted: () -> Boolean = { false }): TempMailSession =
        generateRealTempMailForAttempt(attempt = 0, isAborted = isAborted)

    private fun listEndpointFor(email: String): String =
        "$MAILBOX_URL?address=${enc(email)}"

    private fun detailEndpointFor(mailId: String, email: String): String =
        if (email.isNotBlank()) {
            "$MESSAGE_URL/${enc(mailId)}?mailbox=${enc(email)}"
        } else {
            "$MESSAGE_URL/${enc(mailId)}"
        }

    suspend fun getInboxMailIds(
        email: String,
        token: String = "",
        isAborted: () -> Boolean = { false }
    ): List<String> {
        if (email.isBlank()) return emptyList()
        return try {
            val raw = fetchJsonWithRetry(
                url = listEndpointFor(email),
                stickyKey = email,
                maxRetries = 1,
                isAborted = isAborted
            )
            extractMailArray(raw).mapNotNull { mailIdOf(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private suspend fun fetchMailDetail(
        mailId: String,
        email: String,
        isAborted: () -> Boolean
    ): JSONObject? {
        val raw = fetchJsonWithRetry(
            url = detailEndpointFor(mailId, email),
            stickyKey = email,
            maxRetries = MAX_RETRIES,
            isAborted = isAborted
        )
        return try {
            normalizeApiMailObject(JSONObject(raw))
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun waitForCode(
        email: String,
        token: String = "",
        timeoutMs: Long = 120_000L,
        excludeIds: Set<String> = emptySet(),
        serviceFilter: MailServiceFilter = MailServiceFilter.ANY,
        isAborted: () -> Boolean = { false }
    ): String? {
        val pollStartMs = System.currentTimeMillis()
        val deadline = pollStartMs + timeoutMs
        val checkedNoCodeIds = HashSet<String>()

        while (System.currentTimeMillis() < deadline) {
            if (isAborted()) return null
            try {
                val rawListJson = fetchJsonWithRetry(
                    url = listEndpointFor(email),
                    stickyKey = email,
                    maxRetries = MAX_RETRIES,
                    isAborted = isAborted
                )
                // GrabMail /api/v1/mailbox returns newest messages first
                val sortedMails = extractMailArray(rawListJson)

                val freshItems = sortedMails.filter { item ->
                    val id = mailIdOf(item)
                    id == null || (!excludeIds.contains(id) && !checkedNoCodeIds.contains(id))
                }

                val detailCache = HashMap<String, Pair<JSONObject, Boolean>>()
                suspend fun getFullDetail(item: JSONObject): Pair<JSONObject, Boolean> {
                    val id = mailIdOf(item)
                    if (id != null && detailCache.containsKey(id)) {
                        return detailCache[id]!!
                    }
                    var detail = item
                    var fetchedOk = false
                    if (id != null) {
                        try {
                            val d = fetchMailDetail(id, email, isAborted)
                            if (d != null) {
                                val merged = JSONObject(item.toString())
                                val keys = d.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    merged.put(k, d.get(k))
                                }
                                detail = merged
                                fetchedOk = true
                            }
                        } catch (_: Throwable) {}
                        detailCache[id] = detail to fetchedOk
                    }
                    return detail to fetchedOk
                }

                // Pass 1: Exact service-matched emails (e.g. strictly Muse for MUSE_ONLY, strictly Meta for META_ONLY)
                for (item in freshItems) {
                    val (detail, _) = getFullDetail(item)
                    if (matchesServiceFilter(detail, serviceFilter)) {
                        extractSixDigitCode(detail)?.let { return it }
                    }
                }

                val elapsedMs = System.currentTimeMillis() - pollStartMs

                // Pass 2: Strict non-conflicting fallback + Meta Login Code ('Use code XXXXXX to log in') used by Muse AI
                for (item in freshItems) {
                    val id = mailIdOf(item)
                    val (detail, fetchedOk) = getFullDetail(item)
                    val code = extractSixDigitCode(detail)
                    val allowFallback = when (serviceFilter) {
                        MailServiceFilter.ANY -> true
                        MailServiceFilter.MUSE_ONLY ->
                            (!hasMetaSignal(detail) && isGenericOtpEmail(detail)) ||
                                (elapsedMs >= MUSE_LOGIN_CODE_GRACE_MS &&
                                    isMetaLoginCodeMail(detail) &&
                                    !isMetaSignupConfirmMail(detail))
                        MailServiceFilter.META_ONLY -> !hasMuseSignal(detail) && isGenericOtpEmail(detail)
                    }
                    if (allowFallback && code != null) {
                        return code
                    }
                    if (fetchedOk && id != null && code == null) {
                        checkedNoCodeIds.add(id)
                    }
                }

                // Pass 3: Muse AI (muse.ai) is a Meta product and dispatches login/signup OTPs via Meta mailers.
                // Prefer non-signup-confirm emails first, only falling back to signup confirm after extended grace.
                if (serviceFilter == MailServiceFilter.MUSE_ONLY &&
                    elapsedMs >= MUSE_META_FALLBACK_GRACE_MS
                ) {
                    val prioritized = freshItems.sortedBy { item ->
                        val cached = detailCache[mailIdOf(item)]?.first ?: item
                        when {
                            hasMuseSignal(cached) -> 0
                            isMetaLoginCodeMail(cached) -> 1
                            !isMetaSignupConfirmMail(cached) -> 2
                            else -> 3
                        }
                    }
                    for (item in prioritized) {
                        val (detail, _) = getFullDetail(item)
                        if (isMetaSignupConfirmMail(detail) && elapsedMs < MUSE_SIGNUP_CONFIRM_FALLBACK_MS) {
                            continue
                        }
                        if (isTargetServiceMail(detail) || isGenericOtpEmail(detail)) {
                            extractSixDigitCode(detail)?.let { return it }
                        }
                    }
                }
            } catch (e: CancellationException) {
                return null
            } catch (_: Throwable) {
                // Continue polling until deadline
            }

            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) break
            // Respect GrabMail 60 req/min limit per IP while staying responsive
            val interval = DEFAULT_POLL_INTERVAL_MS + random.nextInt(250).toLong()
            if (!interruptibleSleep(min(interval, remaining), isAborted)) {
                return null
            }
        }
        return null
    }

    private fun stripHtml(html: String?): String {
        if (html.isNullOrBlank()) return ""
        return html
            .replace(STYLE_TAG_REGEX, " ")
            .replace(SCRIPT_TAG_REGEX, " ")
            .replace(HTML_TAG_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    private fun decodeBasicEntities(str: String): String {
        return str
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace(NUMERIC_ENTITY_REGEX) { match ->
                val code = match.groupValues[1].toIntOrNull()
                if (code != null && code in 1..0xFFFF) code.toChar().toString() else match.value
            }
            .replace("&amp;", "&", ignoreCase = true)
    }

    private fun buildNormalizedMailHeader(mail: JSONObject): String = listOf(
        mail.optString("from"),
        mail.optString("from_mail"),
        mail.optString("from_name"),
        mail.optString("sender"),
        mail.optString("subject")
    ).filter { it.isNotBlank() }.joinToString(" ").lowercase()

    private fun buildNormalizedMailAll(mail: JSONObject): String = listOf(
        mail.optString("from"),
        mail.optString("from_mail"),
        mail.optString("from_name"),
        mail.optString("sender"),
        mail.optString("subject"),
        mail.optString("preview"),
        mail.optString("text"),
        stripHtml(mail.optString("html")),
        mail.optString("body")
    ).filter { it.isNotBlank() }.joinToString(" ").lowercase()

    internal fun hasMetaSignal(mail: JSONObject): Boolean {
        val header = buildNormalizedMailHeader(mail)
        val combined = buildNormalizedMailAll(mail)
        val strongMetaSender = header.contains("facebook") ||
            header.contains("facebookmail") ||
            header.contains("accountscenter") ||
            header.contains("meta.ai") ||
            header.contains("@meta.com") ||
            header.contains("meta ai") ||
            header.contains("meta account") ||
            header.contains("instagram")
        val strongMetaBody = combined.contains("facebookmail") ||
            combined.contains("accountscenter.meta.com") ||
            combined.contains("meta.ai") ||
            combined.contains("meta ai") ||
            combined.contains("meta account") ||
            combined.contains("confirm your meta") ||
            (combined.contains("facebook") && !combined.contains("muse"))
        if (strongMetaSender || strongMetaBody) return true
        return !hasMuseSignal(mail) && META_WORD_REGEX.containsMatchIn(combined)
    }

    internal fun hasMuseSignal(mail: JSONObject): Boolean {
        val header = buildNormalizedMailHeader(mail)
        val combined = buildNormalizedMailAll(mail)
        return header.contains("muse.ai") ||
            header.contains("muse ai") ||
            header.contains("@muse") ||
            MUSE_WORD_REGEX.containsMatchIn(header) ||
            combined.contains("muse.ai") ||
            combined.contains("muse ai") ||
            combined.contains("sign in to muse") ||
            combined.contains("welcome to muse") ||
            combined.contains("muse verification") ||
            MUSE_WORD_REGEX.containsMatchIn(combined)
    }

    private fun isGenericOtpEmail(mail: JSONObject): Boolean {
        val combined = buildNormalizedMailAll(mail)
        return combined.contains("one-time") ||
            combined.contains("passcode") ||
            combined.contains("login code") ||
            combined.contains("to log in") ||
            combined.contains("log in to your meta") ||
            combined.contains("sign-in code") ||
            combined.contains("verification code") ||
            combined.contains("confirmation code") ||
            combined.contains("security code") ||
            combined.contains("6-digit code") ||
            combined.contains("confirm your account") ||
            combined.contains("code to sign up")
    }

    internal fun isMetaLoginCodeMail(mail: JSONObject): Boolean {
        if (isMetaSignupConfirmMail(mail)) return false
        val combined = buildNormalizedMailAll(mail)
        return combined.contains("login code") ||
            combined.contains("to log in") ||
            combined.contains("log in to your meta") ||
            combined.contains("sign-in code") ||
            combined.contains("sign in to muse")
    }

    internal fun isMetaSignupConfirmMail(mail: JSONObject): Boolean {
        if (hasMuseSignal(mail)) return false
        val combined = buildNormalizedMailAll(mail)
        return combined.contains("confirm your email address") ||
            combined.contains("for your new meta account")
    }

    internal fun matchesServiceFilter(mail: JSONObject, filter: MailServiceFilter): Boolean {
        val header = buildNormalizedMailHeader(mail)
        return when (filter) {
            MailServiceFilter.MUSE_ONLY -> {
                val explicitMetaSender = header.contains("facebook") ||
                    header.contains("facebookmail") ||
                    header.contains("accountscenter") ||
                    header.contains("meta.ai") ||
                    header.contains("@meta.com") ||
                    header.contains("meta account") ||
                    header.contains("meta ai")
                if (explicitMetaSender && !header.contains("muse")) return false
                hasMuseSignal(mail) && !hasMetaSignal(mail)
            }
            MailServiceFilter.META_ONLY -> {
                if (header.contains("muse.ai") || header.contains("muse ai")) return false
                hasMetaSignal(mail) && !hasMuseSignal(mail)
            }
            MailServiceFilter.ANY -> isTargetServiceMail(mail)
        }
    }

    private fun isTargetServiceMail(mail: JSONObject): Boolean {
        val combined = buildNormalizedMailAll(mail)
        return combined.contains("meta ai") ||
            combined.contains("meta.ai") ||
            combined.contains("muse ai") ||
            combined.contains("muse.ai") ||
            combined.contains("facebook") ||
            combined.contains("facebookmail") ||
            combined.contains("accountscenter") ||
            combined.contains("confirm your account") ||
            combined.contains("confirmation code") ||
            combined.contains("verification") ||
            combined.contains("code") ||
            META_WORD_REGEX.containsMatchIn(combined) ||
            MUSE_WORD_REGEX.containsMatchIn(combined)
    }

    internal fun extractSixDigitCode(mail: JSONObject): String? {
        val candidates = listOf(
            mail.optString("subject"),
            mail.optString("preview"),
            mail.optString("text"),
            mail.optString("body"),
            stripHtml(mail.optString("html"))
        )
        for (rawField in candidates) {
            extractContextualSixDigitCode(rawField)?.let { return it }
        }
        for (rawField in candidates) {
            extractSixDigitCodeFromText(rawField)?.let { return it }
        }
        return null
    }

    private fun normalizeFieldForCodeScan(rawField: String): String {
        val normalized = if (rawField.contains("<") && rawField.contains(">")) {
            stripHtml(rawField)
        } else {
            rawField
        }
        return decodeBasicEntities(normalized)
    }

    private fun extractContextualSixDigitCode(rawField: String): String? {
        if (rawField.isBlank()) return null
        val field = normalizeFieldForCodeScan(rawField)
        val prefix = PREFIX_CODE_REGEX.find(field)
        if (prefix != null) {
            val digits = prefix.groupValues[1].filter { it.isDigit() }
            if (digits.length == 6) return digits
        }
        val contextual = CONTEXTUAL_CODE_REGEX.find(field)
        if (contextual != null) {
            val digits = contextual.groupValues[1].filter { it.isDigit() }
            if (digits.length == 6) return digits
        }
        return null
    }

    internal fun extractSixDigitCodeFromText(rawField: String): String? {
        if (rawField.isBlank()) return null
        val field = normalizeFieldForCodeScan(rawField)
        extractContextualSixDigitCode(field)?.let { return it }
        val strippedColors = field.replace(HEX_COLOR_REGEX, " ")
        val direct6 = SIX_DIGIT_REGEX.find(strippedColors)
        if (direct6 != null) {
            return direct6.value
        }
        return null
    }

    private class NonRetryableHttpException(message: String) : RuntimeException(message)

    private class RateLimitHttpException(
        val code: Int,
        val retryAfterMs: Long,
        message: String
    ) : RuntimeException(message)
}
