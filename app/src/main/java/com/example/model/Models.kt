package com.example.model

import kotlin.random.Random

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

enum class Country2Fa(
    val code: String,
    val displayName: String,
    val dialCode: String,
    val searchTerm: String
) {
    BD("BD", "Bangladesh", "+880", "Bangladesh"),
    IN("IN", "India", "+91", "India"),
    PK("PK", "Pakistan", "+92", "Pakistan"),
    NP("NP", "Nepal", "+977", "Nepal"),
    LK("LK", "Sri Lanka", "+94", "Sri Lanka"),
    US("US", "United States", "+1", "United States"),
    CA("CA", "Canada", "+1", "Canada"),
    GB("GB", "United Kingdom", "+44", "United Kingdom"),
    AU("AU", "Australia", "+61", "Australia"),
    NZ("NZ", "New Zealand", "+64", "New Zealand"),
    MY("MY", "Malaysia", "+60", "Malaysia"),
    SG("SG", "Singapore", "+65", "Singapore"),
    ID("ID", "Indonesia", "+62", "Indonesia"),
    PH("PH", "Philippines", "+63", "Philippines"),
    TH("TH", "Thailand", "+66", "Thailand"),
    VN("VN", "Vietnam", "+84", "Vietnam"),
    JP("JP", "Japan", "+81", "Japan"),
    KR("KR", "South Korea", "+82", "South Korea"),
    TW("TW", "Taiwan", "+886", "Taiwan"),
    HK("HK", "Hong Kong", "+852", "Hong Kong"),
    SA("SA", "Saudi Arabia", "+966", "Saudi Arabia"),
    AE("AE", "United Arab Emirates", "+971", "United Arab Emirates"),
    QA("QA", "Qatar", "+974", "Qatar"),
    KW("KW", "Kuwait", "+965", "Kuwait"),
    OM("OM", "Oman", "+968", "Oman"),
    DE("DE", "Germany", "+49", "Germany"),
    FR("FR", "France", "+33", "France"),
    IT("IT", "Italy", "+39", "Italy"),
    ES("ES", "Spain", "+34", "Spain"),
    NL("NL", "Netherlands", "+31", "Netherlands"),
    PT("PT", "Portugal", "+351", "Portugal"),
    PL("PL", "Poland", "+48", "Poland"),
    SE("SE", "Sweden", "+46", "Sweden"),
    CH("CH", "Switzerland", "+41", "Switzerland"),
    TR("TR", "Turkey", "+90", "Turkey"),
    RU("RU", "Russia", "+7", "Russia"),
    BR("BR", "Brazil", "+55", "Brazil"),
    MX("MX", "Mexico", "+52", "Mexico"),
    AR("AR", "Argentina", "+54", "Argentina"),
    NG("NG", "Nigeria", "+234", "Nigeria"),
    ZA("ZA", "South Africa", "+27", "South Africa"),
    EG("EG", "Egypt", "+20", "Egypt");

    private fun randomDigits(count: Int): String =
        buildString(count) { repeat(count) { append(Random.nextInt(0, 10)) } }

    fun generatePhone(): String {
        return when (this) {
            BD -> "019${randomDigits(8)}"
            IN -> "${listOf("98", "97", "96", "99", "91", "88", "89", "79", "70").random()}${randomDigits(8)}"
            PK -> "3${listOf("00", "01", "12", "13", "21", "33", "45").random()}${randomDigits(7)}"
            NP -> "98${listOf("0", "1", "4", "5", "6").random()}${randomDigits(7)}"
            LK -> "7${listOf("1", "2", "5", "6", "7", "8").random()}${randomDigits(7)}"
            US -> {
                val areas = listOf(
                    "201", "202", "206", "212", "213", "214", "305", "310",
                    "312", "347", "404", "415", "469", "512", "617", "646",
                    "702", "713", "718", "818", "917", "929"
                )
                val area = areas.random()
                var exchange = "${Random.nextInt(2, 10)}${Random.nextInt(0, 10)}${Random.nextInt(0, 10)}"
                if (exchange == "555" || exchange.endsWith("11")) {
                    exchange = "${Random.nextInt(2, 10)}${Random.nextInt(2, 9)}${Random.nextInt(2, 10)}"
                }
                "$area$exchange${Random.nextInt(1000, 10000)}"
            }
            CA -> {
                val areas = listOf(
                    "416", "437", "647", "514", "438", "604", "778", "403",
                    "587", "613", "905", "289", "519", "204", "306", "902"
                )
                val area = areas.random()
                var exchange = "${Random.nextInt(2, 10)}${Random.nextInt(0, 10)}${Random.nextInt(0, 10)}"
                if (exchange == "555" || exchange.endsWith("11")) {
                    exchange = "${Random.nextInt(2, 10)}${Random.nextInt(2, 9)}${Random.nextInt(2, 10)}"
                }
                "$area$exchange${Random.nextInt(1000, 10000)}"
            }
            GB -> "7${listOf("4", "5", "7", "8", "9").random()}${randomDigits(8)}"
            AU -> "4${listOf("1", "2", "3", "5", "7", "8", "9").random()}${randomDigits(7)}"
            NZ -> "2${listOf("1", "2", "7", "9").random()}${randomDigits(7)}"
            MY -> "1${listOf("1", "2", "3", "6", "7", "8", "9").random()}${randomDigits(7)}"
            SG -> "${listOf("8", "9").random()}${randomDigits(7)}"
            ID -> "8${listOf("12", "13", "21", "52", "57", "78", "96").random()}${randomDigits(7)}"
            PH -> "9${listOf("17", "18", "19", "27", "56", "77", "95").random()}${randomDigits(7)}"
            TH -> "${listOf("8", "9", "6").random()}${randomDigits(8)}"
            VN -> "${listOf("90", "91", "93", "96", "97", "98", "32", "35", "70").random()}${randomDigits(7)}"
            JP -> "${listOf("90", "80", "70").random()}${randomDigits(8)}"
            KR -> "10${randomDigits(8)}"
            TW -> "9${listOf("1", "2", "3", "5", "6", "7", "8").random()}${randomDigits(7)}"
            HK -> "${listOf("5", "6", "9").random()}${randomDigits(7)}"
            SA -> "5${listOf("0", "3", "4", "5", "6", "8", "9").random()}${randomDigits(7)}"
            AE -> "5${listOf("0", "2", "4", "5", "6", "8").random()}${randomDigits(7)}"
            QA -> "${listOf("3", "5", "6", "7").random()}${randomDigits(7)}"
            KW -> "${listOf("5", "6", "9").random()}${randomDigits(7)}"
            OM -> "9${listOf("1", "2", "3", "5", "6", "8", "9").random()}${randomDigits(6)}"
            DE -> "1${listOf("51", "52", "57", "60", "62", "70", "71", "76", "79").random()}${randomDigits(7)}"
            FR -> "${listOf("6", "7").random()}${randomDigits(8)}"
            IT -> "3${listOf("20", "28", "33", "47", "48", "49", "51", "88").random()}${randomDigits(7)}"
            ES -> "${listOf("6", "7").random()}${randomDigits(8)}"
            NL -> "6${randomDigits(8)}"
            PT -> "9${listOf("1", "2", "3", "6").random()}${randomDigits(7)}"
            PL -> "${listOf("50", "51", "60", "66", "69", "72", "78", "79", "88").random()}${randomDigits(7)}"
            SE -> "7${listOf("0", "2", "3", "6", "9").random()}${randomDigits(7)}"
            CH -> "7${listOf("6", "7", "8", "9").random()}${randomDigits(7)}"
            TR -> "5${listOf("05", "32", "35", "42", "44", "55").random()}${randomDigits(7)}"
            RU -> "9${listOf("03", "05", "16", "25", "26", "65", "85").random()}${randomDigits(7)}"
            BR -> "${listOf("11", "21", "31", "41", "51", "61", "71", "85").random()}9${randomDigits(8)}"
            MX -> "${listOf("55", "33", "81", "22", "44", "65").random()}${randomDigits(8)}"
            AR -> "911${randomDigits(8)}"
            NG -> "${listOf("803", "805", "806", "809", "810", "813", "903", "909").random()}${randomDigits(7)}"
            ZA -> "${listOf("60", "71", "72", "76", "79", "82", "83", "84").random()}${randomDigits(7)}"
            EG -> "1${listOf("0", "1", "2", "5").random()}${randomDigits(8)}"
        }
    }

    companion object {
        fun fromCode(code: String?): Country2Fa =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: BD
    }
}

enum class AutomationStep(val key: String, val label: String) {
    IDLE("idle", "Idle"),
    STARTING("starting", "Preparing clean session"),
    OPEN_META("open_meta", "Opening meta.ai"),
    CLICK_LOGIN("click_login", "Clicking Log in"),
    CLICK_MOBILE_OPTION("click_mobile_option", "Selecting mobile/email"),
    FILL_EMAIL("fill_email", "Filling random Hotmail"),
    CLICK_CONTINUE_META("click_continue_meta", "Continuing signup"),
    FILL_DOB_PASSWORD("fill_dob_password", "Setting DOB & password"),
    CLICK_CONTINUE_META2("click_continue_meta2", "Confirming DOB & password"),
    FILL_USERNAME("fill_username", "Filling profile details"),
    CLICK_CONTINUE_META3("click_continue_meta3", "Confirming Meta account"),
    CONFIRM_ACCOUNT_CHECK("confirm_account_check", "Confirming Meta account"),
    VERIFY_META_OTP("verify_meta_otp", "Detecting Meta OTP prompt"),
    MUSE_OTP_REDIRECT("muse_otp_redirect", "Muse AI OTP & Human Verification"),
    JOIN_WAITLIST_CHECK("join_waitlist_check", "Join Waitlist verification"),
    OPEN_CONTACT_POINTS("open_contact_points", "1. Opening Contact Info"),
    CLICK_ADD_CONTACT("click_add_contact", "1. Adding new contact"),
    CLICK_ADD_MOBILE("click_add_mobile", "1. Selecting Add mobile"),
    FILL_PHONE_CONTACT("fill_phone_contact", "1. Submitting & verifying phone"),
    OPEN_2FA_URL("open_2fa_url", "2. Opening Accounts Center 2FA"),
    CLICK_GET_STARTED("click_get_started", "2. Starting 2FA setup"),
    CLICK_SMS_WHATSAPP("click_sms_whatsapp", "2. Selecting SMS / WhatsApp"),
    CLICK_CONTINUE_2FA("click_continue_2fa", "2. Continuing 2FA method"),
    FILL_PHONE_2FA("fill_phone_2fa", "2. Filling 2FA phone number"),
    CLICK_NEXT_2FA("click_next_2fa", "2. Submitting 2FA phone"),
    SETUP_AUTH_APP_2FA("setup_auth_app_2fa", "2. Enabling Authentication app 2FA"),
    VERIFY_AUTH_APP_2FA("verify_auth_app_2fa", "2. Verifying 2FA authenticator code"),
    CLICK_EMAIL_CONTACT("click_email_contact", "3. Selecting email to remove"),
    CLICK_DELETE_EMAIL_OPTION("click_delete_email_option", "3. Opening delete email"),
    CONFIRM_DELETE_EMAIL("confirm_delete_email", "3. Confirming email deletion"),
    RELOGIN_AFTER_DELETE("relogin_after_delete", "Re-authenticating session"),
    SAVE_CREDENTIALS("save_credentials", "Saving account record"),
    CLEAR_AND_NEXT("clear_and_next", "Wiping cookies & cooling down"),
    RELOGIN_CHECKPOINT("relogin_checkpoint", "Re-authenticating Meta"),
    MANUAL_CAPTCHA("manual_captcha", "Solve Captcha manually"),
    UPLOAD_SELFIE("upload_selfie", "Uploading verification selfie")
}

data class SavedAccountRecord(
    val phone: String,
    val password: String,
    val username: String,
    val email: String = "",
    val country: String = "BD",
    val dob: String = "06/15/1999",
    val twoFactorKey: String = "",
    val createdAtIso: String = ""
)

data class AutomationLogEntry(
    val id: Long,
    val timestamp: String,
    val message: String,
    val isError: Boolean = false
)

data class RunnerTabUiState(
    val tabIndex: Int,
    val title: String,
    val isRunning: Boolean = false,
    val currentStep: AutomationStep = AutomationStep.IDLE,
    val completedCount: Int = 0,
    val currentWebUrl: String = "about:blank",
    val isIsolatedProfile: Boolean = false,
    val lastError: String? = null,
    val logs: List<AutomationLogEntry> = emptyList()
)

data class TelegramChannelConfig(
    val id: String = "",
    val channelTitle: String = "AutoTask Official Channel",
    val channelUrl: String = "",
    val description: String = "Join our Telegram channel for latest APK updates & support.",
    val requireJoinBeforeRun: Boolean = false,
    val updatedByUid: String = ""
) {
    fun hasConfiguredChannel(): Boolean = normalizedJoinUrl().isNotBlank()

    fun normalizedJoinUrl(): String = normalizeTelegramUrl(channelUrl)

    fun telegramAppUri(): String? = buildTelegramAppUri(normalizedJoinUrl())

    companion object {
        fun normalizeTelegramUrl(rawInput: String): String {
            val raw = rawInput.trim()
            if (raw.isBlank()) return ""
            if (raw.startsWith("@")) {
                val handle = raw.removePrefix("@").trim().takeWhile { !it.isWhitespace() }
                return if (handle.matches(Regex("^[a-zA-Z0-9_]{4,64}$"))) {
                    "https://t.me/$handle"
                } else {
                    ""
                }
            }
            val lower = raw.lowercase()
            return when {
                lower.startsWith("https://t.me/") -> raw
                lower.startsWith("http://t.me/") -> "https://" + raw.removePrefix("http://")
                lower.startsWith("https://telegram.me/") -> raw
                lower.startsWith("http://telegram.me/") -> "https://" + raw.removePrefix("http://")
                lower.startsWith("t.me/") -> "https://$raw"
                lower.startsWith("telegram.me/") -> "https://$raw"
                lower.startsWith("tg://resolve?domain=") -> {
                    val domain = raw.substringAfter("domain=").substringBefore("&").trim()
                    if (domain.isNotBlank()) "https://t.me/$domain" else ""
                }
                lower.startsWith("tg://join?invite=") -> {
                    val invite = raw.substringAfter("invite=").substringBefore("&").trim()
                    if (invite.isNotBlank()) "https://t.me/+$invite" else ""
                }
                !raw.contains("://") && !raw.contains(" ") && raw.matches(Regex("^[a-zA-Z0-9_]{4,64}$")) ->
                    "https://t.me/$raw"
                else -> ""
            }
        }

        fun buildTelegramAppUri(httpsUrl: String): String? {
            if (httpsUrl.isBlank()) return null
            val path = httpsUrl
                .removePrefix("https://t.me/")
                .removePrefix("https://telegram.me/")
                .trim()
                .trimStart('/')
            if (path.isBlank()) return null
            return when {
                path.startsWith("+") -> {
                    val invite = path.removePrefix("+").substringBefore("?").substringBefore("/")
                    if (invite.isNotBlank()) "tg://join?invite=$invite" else null
                }
                path.startsWith("joinchat/") -> {
                    val invite = path.removePrefix("joinchat/").substringBefore("?").substringBefore("/")
                    if (invite.isNotBlank()) "tg://join?invite=$invite" else null
                }
                else -> {
                    val domain = path.substringBefore("?").substringBefore("/")
                    if (domain.isNotBlank()) "tg://resolve?domain=$domain" else null
                }
            }
        }
    }
}
