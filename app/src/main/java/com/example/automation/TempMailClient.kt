package com.example.automation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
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

class TempMailClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    enum class MailServiceFilter {
        ANY,
        META_ONLY,
        MUSE_ONLY
    }

    companion object {
        private const val BASE_URL = "https://tempmail.plus"
        private const val MAIL_TM_BASE_URL = "https://api.mail.tm"
        private const val MAIL_TM_TOKEN_PREFIX = "mailtm:"
        private const val MAIL_GW_BASE_URL = "https://api.mail.gw"
        private const val MAIL_GW_TOKEN_PREFIX = "mailgw:"
        private const val API_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        private val DOMAINS = listOf(
            "mailto.plus",
            "fexpost.com",
            "fexbox.org",
            "mailbox.in.ua",
            "rover.info",
            "fextemp.com",
            "any.pink",
            "merepost.com"
        )
        private val HUMAN_FIRST_PARTS = listOf(
            "alex", "sarah", "emma", "liam", "noah", "olivia", "mia", "lucas",
            "ethan", "chloe", "daniel", "sophia", "grace", "mason", "hannah", "owen"
        )
        private val HUMAN_LAST_PARTS = listOf(
            "miller", "davis", "clark", "lewis", "walker", "hall", "allen", "young",
            "king", "wright", "scott", "green", "adams", "baker", "nelson", "carter"
        )
        private const val DEFAULT_POLL_INTERVAL_MS = 550L
        private const val MUSE_META_FALLBACK_GRACE_MS = 14_000L
        private const val MAX_RETRIES = 3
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
    private val mailTmDomainsCache = LinkedHashSet<String>()
    private val stateLock = Any()
    private var emailNonce = 0
    private var domainCursor = -1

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
        token: String,
        maxRetries: Int = MAX_RETRIES,
        isAborted: () -> Boolean
    ): String {
        var lastError: Throwable? = null
        for (attempt in 0..maxRetries) {
            if (isAborted()) throw CancellationException("Aborted")
            try {
                val bodyString = withContext(Dispatchers.IO) {
                    val reqBuilder = Request.Builder()
                        .url(url)
                        .get()
                        .header("Accept", "application/json")
                        .header("Cache-Control", "no-store")
                        .header("User-Agent", API_USER_AGENT)
                    if (bearerProviderBaseUrl(token) != null) {
                        val bearer = bearerJwt(token)
                        if (bearer.isNotBlank()) {
                            reqBuilder.header("Authorization", "Bearer $bearer")
                        }
                    } else {
                        reqBuilder.header("X-Requested-With", "XMLHttpRequest")
                        if (token.isNotBlank()) {
                            reqBuilder.header("X-Epin", token)
                        }
                    }
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        val code = resp.code
                        if (code == 429 || code == 502 || code == 503 || code == 529) {
                            val retryAfterSec = resp.header("Retry-After")?.toLongOrNull() ?: 0L
                            throw RateLimitHttpException(
                                code = code,
                                retryAfterMs = (retryAfterSec * 1000L).coerceIn(0L, 15_000L),
                                message = "HTTP $code from TempMail API"
                            )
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
            } catch (e: Throwable) {
                lastError = e
                if (attempt < maxRetries) {
                    val jitter = random.nextInt(350).toLong()
                    val backoff = if (e is RateLimitHttpException && e.code == 429) {
                        maxOf(e.retryAfterMs, (1200.0 * 2.0.pow(attempt.toDouble())).toLong() + jitter)
                    } else {
                        450L * (attempt + 1) + jitter
                    }
                    if (!interruptibleSleep(backoff, isAborted)) {
                        throw CancellationException("Aborted")
                    }
                }
            }
        }
        throw lastError ?: IllegalStateException("TempMail request failed")
    }

    private suspend fun postJson(
        url: String,
        payload: JSONObject,
        isAborted: () -> Boolean
    ): JSONObject {
        if (isAborted()) throw CancellationException("Aborted")
        return withContext(Dispatchers.IO) {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val body = payload.toString().toRequestBody(mediaType)
            val req = Request.Builder()
                .url(url)
                .post(body)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", API_USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} from TempMail API: $raw")
                }
                if (raw.isBlank()) JSONObject() else JSONObject(raw)
            }
        }
    }

    private fun extractMailArray(rawJson: String): List<JSONObject> {
        val parsed = JSONTokener(rawJson.trim()).nextValue()
        val arr: JSONArray? = when (parsed) {
            is JSONArray -> parsed
            is JSONObject -> {
                parsed.optJSONArray("mail_list")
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
        val raw = obj.opt("mail_id") ?: obj.opt("id") ?: obj.opt("_id") ?: return null
        if (raw == JSONObject.NULL) return null
        val s = raw.toString().trim()
        return s.ifEmpty { null }
    }

    fun isTempMailDomain(email: String): Boolean {
        val domain = email.trim().substringAfter('@', "").lowercase()
        if (domain.isBlank()) return false
        val inMailTm = synchronized(stateLock) {
            mailTmDomainsCache.any { it.equals(domain, ignoreCase = true) }
        }
        return inMailTm || DOMAINS.any { it.equals(domain, ignoreCase = true) }
    }

    private fun bearerProviderBaseUrl(token: String): String? = when {
        token.startsWith(MAIL_TM_TOKEN_PREFIX) -> MAIL_TM_BASE_URL
        token.startsWith(MAIL_GW_TOKEN_PREFIX) -> MAIL_GW_BASE_URL
        else -> null
    }

    private fun bearerJwt(token: String): String = when {
        token.startsWith(MAIL_TM_TOKEN_PREFIX) -> token.removePrefix(MAIL_TM_TOKEN_PREFIX)
        token.startsWith(MAIL_GW_TOKEN_PREFIX) -> token.removePrefix(MAIL_GW_TOKEN_PREFIX)
        else -> token
    }

    suspend fun generateRealTempMail(
        preferMailTm: Boolean = true,
        isAborted: () -> Boolean = { false }
    ): TempMailSession {
        return if (preferMailTm) {
            generateRealTempMailForAttempt(attempt = 0, isAborted = isAborted)
        } else {
            generateRealTempMailForAttempt(attempt = 2, isAborted = isAborted)
        }
    }

    suspend fun generateRealTempMailForAttempt(
        attempt: Int,
        isAborted: () -> Boolean = { false }
    ): TempMailSession {
        val orderedProviders: List<suspend () -> TempMailSession> = when (attempt.mod(3)) {
            0 -> listOf(
                { generateMailTmEmail(isAborted) },
                { generateMailGwEmail(isAborted) },
                { generateRandomEmail(isAborted) }
            )
            1 -> listOf(
                { generateMailGwEmail(isAborted) },
                { generateMailTmEmail(isAborted) },
                { generateRandomEmail(isAborted) }
            )
            else -> listOf(
                { generateRandomEmail(isAborted) },
                { generateMailTmEmail(isAborted) },
                { generateMailGwEmail(isAborted) }
            )
        }
        var lastError: Throwable? = null
        for (provider in orderedProviders) {
            if (isAborted()) throw CancellationException("Aborted")
            try {
                return provider()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("All TempMail API providers failed")
    }

    suspend fun generateMailTmEmail(isAborted: () -> Boolean = { false }): TempMailSession =
        generateBearerApiEmail(MAIL_TM_BASE_URL, MAIL_TM_TOKEN_PREFIX, isAborted)

    suspend fun generateMailGwEmail(isAborted: () -> Boolean = { false }): TempMailSession =
        generateBearerApiEmail(MAIL_GW_BASE_URL, MAIL_GW_TOKEN_PREFIX, isAborted)

    private suspend fun generateBearerApiEmail(
        baseUrl: String,
        tokenPrefix: String,
        isAborted: () -> Boolean
    ): TempMailSession {
        if (isAborted()) throw CancellationException("Aborted")
        val domainsRaw = fetchJsonWithRetry("$baseUrl/domains?page=1", "", 1, isAborted)
        val parsed = JSONTokener(domainsRaw.trim()).nextValue()
        val arr = when (parsed) {
            is JSONObject -> parsed.optJSONArray("hydra:member") ?: JSONArray()
            is JSONArray -> parsed
            else -> JSONArray()
        }
        val activeDomains = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val domain = obj.optString("domain", "").trim().lowercase()
                val active = obj.optBoolean("isActive", true)
                val isPrivate = obj.optBoolean("isPrivate", false)
                if (domain.isNotBlank() && active && !isPrivate) {
                    add(domain)
                }
            }
        }
        if (activeDomains.isEmpty()) {
            throw IllegalStateException("No active domains returned by $baseUrl")
        }
        synchronized(stateLock) {
            mailTmDomainsCache.addAll(activeDomains)
        }
        var lastError: Throwable? = null
        for (attempt in 0..2) {
            val domain = activeDomains[(attempt + random.nextInt(activeDomains.size)) % activeDomains.size]
            val address = synchronized(stateLock) {
                var candidate = "${createRandomUsername()}@$domain"
                var guard = 0
                while (usedEmailsInSession.contains(candidate.lowercase()) && guard < 12) {
                    candidate = "${createRandomUsername()}@$domain"
                    guard++
                }
                usedEmailsInSession.add(candidate.lowercase())
                candidate
            }
            val accountPassword = "Tm!${System.currentTimeMillis().toString(36)}Aa9"
            try {
                val accPayload = JSONObject()
                    .put("address", address)
                    .put("password", accountPassword)
                postJson("$baseUrl/accounts", accPayload, isAborted)
                val tokenResp = postJson("$baseUrl/token", accPayload, isAborted)
                val jwt = tokenResp.optString("token", "").trim()
                if (jwt.isBlank()) throw IllegalStateException("Empty JWT token from $baseUrl")
                return TempMailSession(
                    email = address,
                    token = "$tokenPrefix$jwt",
                    hiddenEmail = ""
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Failed to register inbox via $baseUrl")
    }

    suspend fun generateRandomEmail(isAborted: () -> Boolean = { false }): TempMailSession {
        val startCursor = synchronized(stateLock) {
            domainCursor = if (domainCursor < 0) {
                random.nextInt(DOMAINS.size)
            } else {
                (domainCursor + 1 + random.nextInt(DOMAINS.size - 1)) % DOMAINS.size
            }
            domainCursor
        }

        var lastError: Throwable? = null
        for (i in DOMAINS.indices) {
            if (isAborted()) throw CancellationException("Aborted")
            val domain = DOMAINS[(startCursor + i) % DOMAINS.size]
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
            val token = ""
            try {
                val url = "$BASE_URL/api/mails?email=${enc(email)}&limit=20&epin=${enc(token)}"
                val raw = fetchJsonWithRetry(url, token, MAX_RETRIES, isAborted)
                val trimmed = raw.trim()
                if (trimmed.startsWith("{")) {
                    val obj = JSONObject(trimmed)
                    if (obj.has("result") && !obj.optBoolean("result", true)) {
                        val errMsg = obj.optJSONObject("err")?.optString("msg")
                            ?: "TempMail Plus error"
                        throw IllegalStateException(errMsg)
                    }
                }
                val existingMails = extractMailArray(trimmed)
                if (existingMails.isNotEmpty() && i < 4) {
                    continue
                }
                return TempMailSession(email = email, token = token, hiddenEmail = "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Failed to initialize TempMail Plus inbox")
    }

    private fun listEndpointFor(email: String, token: String): String {
        val bearerBase = bearerProviderBaseUrl(token)
        return if (bearerBase != null) {
            "$bearerBase/messages?page=1"
        } else {
            "$BASE_URL/api/mails?email=${enc(email)}&limit=20&epin=${enc(token)}"
        }
    }

    private fun detailEndpointFor(mailId: String, email: String, token: String): String {
        val bearerBase = bearerProviderBaseUrl(token)
        return if (bearerBase != null) {
            "$bearerBase/messages/${enc(mailId)}"
        } else {
            "$BASE_URL/api/mails/${enc(mailId)}?email=${enc(email)}&epin=${enc(token)}"
        }
    }

    suspend fun getInboxMailIds(
        email: String,
        token: String = "",
        isAborted: () -> Boolean = { false }
    ): List<String> {
        if (email.isBlank()) return emptyList()
        return try {
            val url = listEndpointFor(email, token)
            val raw = fetchJsonWithRetry(url, token, 1, isAborted)
            extractMailArray(raw).mapNotNull { mailIdOf(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private suspend fun fetchMailDetail(
        mailId: String,
        token: String,
        email: String,
        isAborted: () -> Boolean
    ): JSONObject? {
        val url = detailEndpointFor(mailId, email, token)
        val raw = fetchJsonWithRetry(url, token, MAX_RETRIES, isAborted)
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
                val listUrl = listEndpointFor(email, token)
                val rawListJson = fetchJsonWithRetry(listUrl, token, MAX_RETRIES, isAborted)
                val sortedMails = extractMailArray(rawListJson).sortedByDescending {
                    mailIdOf(it)?.toLongOrNull() ?: 0L
                }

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
                            val d = fetchMailDetail(id, token, email, isAborted)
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

                // Pass 2: Strict non-conflicting fallback only
                for (item in freshItems) {
                    val id = mailIdOf(item)
                    val (detail, fetchedOk) = getFullDetail(item)
                    val code = extractSixDigitCode(detail)
                    val allowFallback = when (serviceFilter) {
                        MailServiceFilter.ANY -> true
                        MailServiceFilter.MUSE_ONLY -> !hasMetaSignal(detail) && isGenericOtpEmail(detail)
                        MailServiceFilter.META_ONLY -> !hasMuseSignal(detail) && isGenericOtpEmail(detail)
                    }
                    if (allowFallback && code != null) {
                        return code
                    }
                    // Only cache emails with NO code so delayed Meta-delivered Muse codes remain eligible in Pass 3
                    if (fetchedOk && id != null && code == null) {
                        checkedNoCodeIds.add(id)
                    }
                }

                // Pass 3: Muse AI (muse.ai) is a Meta product and frequently dispatches signup OTPs via Meta mailers.
                // After the strict isolation grace window, accept any brand-new target/OTP email not in excludeIds.
                if (serviceFilter == MailServiceFilter.MUSE_ONLY &&
                    System.currentTimeMillis() - pollStartMs >= MUSE_META_FALLBACK_GRACE_MS
                ) {
                    for (item in freshItems) {
                        val (detail, _) = getFullDetail(item)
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
            val interval = DEFAULT_POLL_INTERVAL_MS + random.nextInt(150).toLong()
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
            combined.contains("sign-in code") ||
            combined.contains("verification code") ||
            combined.contains("confirmation code") ||
            combined.contains("security code") ||
            combined.contains("6-digit code") ||
            combined.contains("confirm your account") ||
            combined.contains("code to sign up")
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
            mail.optString("text"),
            mail.optString("body"),
            stripHtml(mail.optString("html"))
        )
        // Prioritize explicit OTP/code contextual phrases across ALL fields before falling back to bare 6-digit scans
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

    private class RateLimitHttpException(
        val code: Int,
        val retryAfterMs: Long,
        message: String
    ) : RuntimeException(message)
}
