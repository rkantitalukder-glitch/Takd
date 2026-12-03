package com.example

import com.example.automation.AutomationFlowState
import com.example.automation.DeviceProfileCatalog
import com.example.automation.TempMailClient
import com.example.automation.TotpGenerator
import com.example.automation.WebViewAutomationEngine
import com.example.automation.WebViewStateDetector
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.TelegramChannelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun `totp generates valid 6-digit RFC 6238 code`() {
        val secret = "JBSWY3DPEHPK3PXP"
        assertTrue(TotpGenerator.isValidBase32Secret(secret))
        val code = TotpGenerator.generateTotp(secret, nowMillis = 59_000L)
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
        assertEquals("287082", TotpGenerator.generateTotp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", nowMillis = 59_000L))
    }

    @Test
    fun `all countries generate numeric national numbers across 20 cycles`() {
        repeat(20) {
            Country2Fa.entries.forEach { country ->
                val phone = country.generatePhone()
                assertTrue("${country.code} generated invalid phone: $phone", phone.length >= 8 && phone.all { it.isDigit() })
            }
        }
    }

    @Test
    fun `telegram channel normalizes links and app uris`() {
        val normalized = TelegramChannelConfig.normalizeTelegramUrl("@rsmarketin")
        assertEquals("https://t.me/rsmarketin", normalized)
        assertEquals("tg://resolve?domain=rsmarketin", TelegramChannelConfig.buildTelegramAppUri(normalized))
    }

    @Test
    fun `runner tab ui state defaults to 4 isolated idle slots`() {
        val tabs = List(4) { idx -> RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}") }
        assertEquals(4, tabs.size)
        assertFalse(tabs.any { it.isRunning })
        assertEquals(AutomationStep.IDLE, tabs.first().currentStep)
    }

    @Test
    fun `muse otp redirect, join waitlist check, and serial contact add to 2fa to mail delete ordering`() {
        val steps = AutomationStep.entries
        val confirmMeta3Idx = steps.indexOf(AutomationStep.CLICK_CONTINUE_META3)
        val confirmCheckIdx = steps.indexOf(AutomationStep.CONFIRM_ACCOUNT_CHECK)
        val verifyOtpIdx = steps.indexOf(AutomationStep.VERIFY_META_OTP)
        val museOtpIdx = steps.indexOf(AutomationStep.MUSE_OTP_REDIRECT)
        val waitlistIdx = steps.indexOf(AutomationStep.JOIN_WAITLIST_CHECK)
        val openContactIdx = steps.indexOf(AutomationStep.OPEN_CONTACT_POINTS)
        val fillContactPhoneIdx = steps.indexOf(AutomationStep.FILL_PHONE_CONTACT)
        val open2FaIdx = steps.indexOf(AutomationStep.OPEN_2FA_URL)
        val verifyAuthAppIdx = steps.indexOf(AutomationStep.VERIFY_AUTH_APP_2FA)
        val clickEmailIdx = steps.indexOf(AutomationStep.CLICK_EMAIL_CONTACT)
        val confirmDeleteIdx = steps.indexOf(AutomationStep.CONFIRM_DELETE_EMAIL)

        assertTrue(confirmMeta3Idx >= 0)
        assertEquals(confirmMeta3Idx + 1, confirmCheckIdx)
        assertEquals(confirmCheckIdx + 1, verifyOtpIdx)
        assertEquals(verifyOtpIdx + 1, museOtpIdx)
        assertEquals(museOtpIdx + 1, waitlistIdx)
        assertEquals(waitlistIdx + 1, openContactIdx)
        assertTrue(fillContactPhoneIdx < open2FaIdx)
        assertTrue(verifyAuthAppIdx < clickEmailIdx)
        assertTrue(clickEmailIdx < confirmDeleteIdx)
        assertTrue(steps.contains(AutomationStep.RELOGIN_CHECKPOINT))
        assertTrue(steps.contains(AutomationStep.MANUAL_CAPTCHA))

        // Verify post-waitlist stage helper strictly executes 1. Contact Add -> 2. 2FA -> 3. Mail Delete
        val postOrder = WebViewAutomationEngine.postWaitlistStageOrder()
        assertEquals(AutomationStep.OPEN_CONTACT_POINTS, postOrder.first())
        assertTrue(postOrder.indexOf(AutomationStep.FILL_PHONE_CONTACT) < postOrder.indexOf(AutomationStep.OPEN_2FA_URL))
        assertTrue(postOrder.indexOf(AutomationStep.VERIFY_AUTH_APP_2FA) < postOrder.indexOf(AutomationStep.CLICK_EMAIL_CONTACT))
    }

    @Test
    fun `tempmail otp extractor parses meta codes and ignores hex or year noise`() {
        val client = TempMailClient()
        assertEquals("503383", client.extractSixDigitCodeFromText("503383 is your Meta confirmation code"))
        assertEquals("482910", client.extractSixDigitCodeFromText("Verification code: 482-910"))
        assertEquals("914205", client.extractSixDigitCodeFromText("Enter OTP 914 205 to confirm your account"))
        assertEquals("736194", client.extractSixDigitCodeFromText("<div style='color:#123456'>Your security code is <b>736194</b></div>"))
        assertNull(client.extractSixDigitCodeFromText("No code here #654321 and year 2026"))
    }

    @Test
    fun `device, browser, and mac catalogs assign disjoint rotating identities across all 4 tabs over 20 rotations`() {
        val allBrowsersAcrossAllRotations = mutableListOf<Set<String>>()
        for (rot in 0 until 20) {
            val profilesAtRot = (0..3).map { tab -> DeviceProfileCatalog.profileFor(tab, rot) }
            val browsersAtRot = (0..3).map { tab -> com.example.automation.BrowserProfileCatalog.browserFor(tab, rot) }
            val macsAtRot = (0..3).map { tab -> DeviceProfileCatalog.generateUniqueMacAddress(tab, rot, rot + 11) }

            assertEquals(4, profilesAtRot.map { it.id }.toSet().size)
            assertEquals(4, profilesAtRot.map { it.model }.toSet().size)
            assertEquals(4, profilesAtRot.map { it.glRenderer }.toSet().size)
            assertEquals(4, browsersAtRot.map { it.id }.toSet().size)
            assertEquals(4, macsAtRot.toSet().size)
            assertTrue(macsAtRot[0].startsWith("02:"))
            assertTrue(macsAtRot[1].startsWith("06:"))
            assertTrue(macsAtRot[2].startsWith("0A:"))
            assertTrue(macsAtRot[3].startsWith("0E:"))

            val macRegex = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
            macsAtRot.forEach { mac ->
                assertTrue("Invalid MAC format: $mac", macRegex.matches(mac))
            }

            allBrowsersAcrossAllRotations.add(browsersAtRot.map { it.id }.toSet())

            profilesAtRot.indices.forEach { tab ->
                val profile = profilesAtRot[tab]
                val browser = browsersAtRot[tab]
                val mac = macsAtRot[tab]
                val ua = profile.buildUserAgent("134.0.6998.135", browser)
                assertFalse("UA must omit WebView marker: $ua", ua.contains("; wv"))
                assertTrue(ua.contains(profile.model))
                assertTrue(ua.contains("Chrome/134.0.6998.135"))
                val stealth = profile.buildDocumentStartStealthJs(
                    chromeFullVersion = "134.0.6998.135",
                    chromeMajorVersion = "134",
                    sessionSeed = rot + 100,
                    browser = browser,
                    macAddress = mac
                )
                assertFalse("Platform typo check failed", stealth.contains("Linux armv81"))
                assertFalse("Must not leak chrome.runtime on mobile", stealth.contains("runtime: {}"))
                assertFalse("Must not return undefined for webdriver", stealth.contains("return undefined"))
                assertTrue(stealth.contains("Navigator.prototype"))
                assertTrue(stealth.contains("Screen.prototype"))
                assertTrue(stealth.contains("Function.prototype"))
                assertTrue(stealth.contains(profile.model))
                assertTrue(stealth.contains(browser.brandName))
                assertTrue(stealth.contains("RTCPeerConnection"))
                assertTrue(stealth.contains("enumerateDevices"))
                assertTrue(stealth.contains("toDataURL"))
                assertTrue(stealth.contains("window.__atStealthApplied"))
            }
        }
        val tab0Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(0, rot).id }.toSet()
        val tab1Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(1, rot).id }.toSet()
        val tab2Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(2, rot).id }.toSet()
        val tab3Pool = (0..6).map { rot -> DeviceProfileCatalog.profileFor(3, rot).id }.toSet()
        assertEquals(7, tab0Pool.size)
        assertEquals(7, tab1Pool.size)
        assertEquals(7, tab2Pool.size)
        assertEquals(7, tab3Pool.size)
        assertTrue((tab0Pool intersect tab1Pool).isEmpty())
        assertTrue((tab2Pool intersect tab3Pool).isEmpty())

        // Also ensure each tab rotates browser on Access Denied without overlapping other tabs' pools
        val browserPools = (0..3).map { tab ->
            (0..2).map { rot -> com.example.automation.BrowserProfileCatalog.browserFor(tab, rot).id }.toSet()
        }
        browserPools.forEach { pool -> assertEquals(3, pool.size) }
        assertTrue((browserPools[0] intersect browserPools[1]).isEmpty())
        assertTrue((browserPools[2] intersect browserPools[3]).isEmpty())
    }

    @Test
    fun `random hotmail generator always produces fresh unique hotmail addresses and ignores alternate domains on access denied`() {
        for (step in 0..10) {
            assertEquals("hotmail.com", com.example.automation.WebViewAutomationEngine.domainForAccessDeniedStep(step))
        }
        val generated = (1..100).map { com.example.automation.WebViewAutomationEngine.generateRandomHotmail() }
        generated.forEach { email ->
            assertEquals(email, email.lowercase())
            assertTrue("Expected @hotmail.com suffix: $email", email.endsWith("@hotmail.com"))
            val local = email.substringBefore("@")
            assertTrue("Local part too short: $email", local.length >= 8)
            assertTrue("Invalid email characters: $email", local.all { it.isLetterOrDigit() || it == '.' || it == '_' })
        }
        assertEquals("Expected 100% unique fresh Hotmail addresses", 100, generated.toSet().size)
    }

    @Test
    fun `unified threat detector classifies access denied, rate limits, locked accounts, broken pages, and valid checkpoints`() {
        // HTTP 403 & 429
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.ACCESS_DENIED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot("https://auth.meta.com/", "", 403, false).kind
        )
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.RATE_LIMITED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot("https://auth.meta.com/", "", 429, false).kind
        )

        // Akamai / CDN Access Denied + multilingual messages
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.ACCESS_DENIED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://auth.meta.com/",
                "access denied you don't have permission to access this server reference #18.2a3f",
                200,
                false
            ).kind
        )
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.ACCESS_DENIED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://auth.meta.com/",
                "vous n'êtes pas autorisé à accéder à cette page",
                200,
                false
            ).kind
        )

        // Account locked / disabled / suspended
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.ACCOUNT_LOCKED_OR_DISABLED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://auth.meta.com/",
                "your account has been disabled for violating our terms",
                200,
                false
            ).kind
        )
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.ACCOUNT_LOCKED_OR_DISABLED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://accountscenter.meta.com/",
                "we suspended your account",
                200,
                false
            ).kind
        )

        // Rate limits
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.RATE_LIMITED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://auth.meta.com/",
                "we noticed suspicious activity. try again in a few minutes.",
                200,
                false
            ).kind
        )

        // Broken Meta page
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.BROKEN_PAGE,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://accountscenter.meta.com/",
                "this page isn't available at the moment. sorry, something went wrong.",
                200,
                false
            ).kind
        )

        // Valid verification checkpoint (must NOT trigger rate limit / false block)
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.NONE,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                "https://auth.meta.com/checkpoint/",
                "confirm that you're human enter the confirmation code",
                200,
                true
            ).kind
        )
    }

    @Test
    fun `phone formatter applies selected country dial code whenever picker absent or unmatched`() {
        val engineCompanion = com.example.automation.WebViewAutomationEngine
        assertEquals(
            "01912345678",
            engineCompanion.formatPhoneForEntry(Country2Fa.BD, "01912345678", hasCountryPicker = true, countryPickerMatched = true)
        )
        assertEquals(
            "+8801912345678",
            engineCompanion.formatPhoneForEntry(Country2Fa.BD, "01912345678", hasCountryPicker = false, countryPickerMatched = false)
        )
        assertEquals(
            "+8801912345678",
            engineCompanion.formatPhoneForEntry(Country2Fa.BD, "01912345678", hasCountryPicker = true, countryPickerMatched = false)
        )
        assertEquals(
            "9812345678",
            engineCompanion.formatPhoneForEntry(Country2Fa.IN, "9812345678", hasCountryPicker = true, countryPickerMatched = true)
        )
        assertEquals(
            "+919812345678",
            engineCompanion.formatPhoneForEntry(Country2Fa.IN, "9812345678", hasCountryPicker = true, countryPickerMatched = false)
        )
        assertEquals(
            "+447412345678",
            engineCompanion.formatPhoneForEntry(Country2Fa.GB, "7412345678", hasCountryPicker = false, countryPickerMatched = false)
        )
    }

    @Test
    fun `profile chooser detector catches continue and use another profile screens`() {
        val engineCompanion = com.example.automation.WebViewAutomationEngine
        assertTrue(
            engineCompanion.isMetaChooserOrProfilePrompt(
                url = "https://auth.meta.com/login/",
                lowerBody = "hedgehog_swan_7612 continue use another profile",
                visibleButtonTexts = listOf("Continue", "Use another profile")
            )
        )
        assertTrue(
            engineCompanion.isMetaChooserOrProfilePrompt(
                url = "https://auth.meta.com/?waterfall_id=123",
                lowerBody = "saved_user continue with another account",
                visibleButtonTexts = listOf("Continue", "Continue with another account")
            )
        )
        assertFalse(
            engineCompanion.isMetaChooserOrProfilePrompt(
                url = "https://auth.meta.com/login/",
                lowerBody = "what's your mobile number or email address? continue",
                visibleButtonTexts = listOf("Continue")
            )
        )
    }

    @Test
    fun `phone form error detector identifies red validation and rate errors`() {
        val engineCompanion = com.example.automation.WebViewAutomationEngine
        assertEquals(
            "try changing your settings later",
            engineCompanion.extractPhoneFormErrorReason(
                "add phone number bangladesh (+880) change 447444004305 try changing your settings later."
            )
        )
        assertEquals(
            "enter a valid phone number",
            engineCompanion.extractPhoneFormErrorReason(
                "add phone number enter a valid phone number next"
            )
        )
        assertNull(
            engineCompanion.extractPhoneFormErrorReason(
                "add phone number united kingdom (+44) change this phone number will be enabled for two-factor authentication"
            )
        )
    }

    @Test
    fun `dob generator randomizes month, day, and year within valid ranges and enforces Month-Day-Year order`() {
        assertEquals(listOf("month", "day", "year"), WebViewAutomationEngine.dobSelectionOrder())
        val seenMonths = mutableSetOf<Int>()
        val seenDays = mutableSetOf<Int>()
        val seenYears = mutableSetOf<Int>()
        repeat(150) {
            val (y, m, d) = WebViewAutomationEngine.generateRandomDob()
            assertTrue("Invalid year: $y", y in 1996..2004)
            assertTrue("Invalid month: $m", m in 1..12)
            assertTrue("Invalid day: $d", d in 1..28)
            seenMonths.add(m)
            seenDays.add(d)
            seenYears.add(y)
        }
        assertTrue("Expected month variety, got $seenMonths", seenMonths.size >= 8)
        assertTrue("Expected day variety, got $seenDays", seenDays.size >= 15)
        assertTrue("Expected year variety, got $seenYears", seenYears.size >= 5)
    }

    @Test
    fun `fresh fingerprint allocator blacklists consumed identities and spoofs timezone and canvas cleanly`() {
        DeviceProfileCatalog.clearBlacklistForTesting()
        try {
            val allocatedKeys = mutableSetOf<String>()
            val allocatedMacs = mutableSetOf<String>()
            val allocatedDeviceIds = mutableSetOf<String>()
            val bundles = Array<DeviceProfileCatalog.FreshFingerprintBundle?>(4) { null }

            for (round in 0 until 8) {
                for (tab in 0..3) {
                    val prev = bundles[tab]
                    val fresh = DeviceProfileCatalog.allocateFreshFingerprint(
                        tabIndex = tab,
                        rotationHint = round,
                        previousBundle = prev
                    )
                    if (prev != null) {
                        assertTrue("Previous bundle must be blacklisted", DeviceProfileCatalog.isBlacklisted(prev))
                        assertTrue("Previous MAC must be blacklisted", DeviceProfileCatalog.isMacBlacklisted(prev.macAddress))
                        assertTrue("Previous Device ID must be blacklisted", DeviceProfileCatalog.isDeviceIdBlacklisted(prev.deviceId))
                    }
                    assertFalse("New bundle must not be blacklisted", DeviceProfileCatalog.isBlacklisted(fresh))
                    assertTrue("Duplicate fingerprint key issued", allocatedKeys.add(fresh.fingerprintKey))
                    assertTrue("Duplicate MAC issued", allocatedMacs.add(fresh.macAddress))
                    assertTrue("Duplicate Device ID issued", allocatedDeviceIds.add(fresh.deviceId))

                    val stealthJs = fresh.deviceProfile.buildDocumentStartStealthJs(
                        chromeFullVersion = "134.0.6998.135",
                        chromeMajorVersion = "134",
                        sessionSeed = fresh.sessionSeed,
                        browser = fresh.browserProfile,
                        macAddress = fresh.macAddress,
                        timezoneId = fresh.timezoneId,
                        utcOffsetMinutes = fresh.utcOffsetMinutes,
                        deviceId = fresh.deviceId,
                        canvasNoiseSeed = fresh.canvasNoiseSeed
                    )
                    assertTrue(stealthJs.contains(fresh.timezoneId))
                    assertTrue(stealthJs.contains("resolvedOptions"))
                    assertTrue(stealthJs.contains("getTimezoneOffset"))
                    assertFalse(stealthJs.contains("__atGlPatched"))
                    assertFalse(stealthJs.contains("__atImgPatched"))
                    assertFalse(stealthJs.contains("__atAudioPatched"))
                    assertFalse(stealthJs.contains("__atPermPatched"))

                    bundles[tab] = fresh
                }
            }
            assertEquals(32, allocatedKeys.size)
            assertEquals(32, allocatedMacs.size)
            assertEquals(32, allocatedDeviceIds.size)
            assertEquals(28, DeviceProfileCatalog.blacklistSize())
        } finally {
            DeviceProfileCatalog.clearBlacklistForTesting()
        }
    }

    @Test
    fun `unified flow state classifier distinguishes meta otp, muse otp, human verification, and join waitlist`() {
        assertEquals(
            AutomationFlowState.META_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/confirm/",
                lowerBody = "enter confirmation code check your email",
                hasOtpInput = true
            )
        )
        assertEquals(
            AutomationFlowState.MUSE_AI_AUTH_OR_EMAIL,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/login",
                lowerBody = "sign in with email",
                hasEmailInput = true
            )
        )
        assertEquals(
            AutomationFlowState.MUSE_AI_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/verify",
                lowerBody = "enter the verification code sent to your email",
                hasOtpInput = true
            )
        )
        assertEquals(
            AutomationFlowState.HUMAN_VERIFICATION_CAPTCHA,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/verify",
                lowerBody = "human verification verify you are human",
                hasHumanVerification = true
            )
        )
        assertEquals(
            AutomationFlowState.JOIN_WAITLIST,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://www.meta.ai/",
                lowerBody = "meta ai is rolling out gradually. join waitlist"
            )
        )
        assertTrue(WebViewAutomationEngine.isJoinWaitlistText("Join the waitlist to get access"))
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_CONTACT,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/personal_info/contact_points",
                lowerBody = "contact info add mobile number"
            )
        )
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_2FA,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/password_and_security/two_factor",
                lowerBody = "two-factor authentication authentication app"
            )
        )
    }

    @Test
    fun `license manager validates, rejects tampered keys, and enforces all 6 plan durations`() {
        val plans = com.example.license.LicenseDuration.entries
        assertEquals(listOf("10 Mins", "20 Mins", "7 Days", "15 Days", "30 Days", "Lifetime"), plans.map { it.label })

        val now = 1_700_000_000_000L
        plans.forEach { plan ->
            val key = com.example.license.LicenseManager.generateKey(plan, issuedAtMs = now)
            assertEquals(plan, com.example.license.LicenseManager.parseDuration(key))

            val active = com.example.license.LicenseManager.validateKey(key, activatedAtMs = now, nowMs = now + 5_000L)
            assertTrue("Expected ${plan.label} key active shortly after activation", active.isValid)
            assertFalse(active.isExpired)

            val durationMs = plan.durationMs
            if (durationMs != null) {
                val expired = com.example.license.LicenseManager.validateKey(key, activatedAtMs = now, nowMs = now + durationMs)
                assertFalse("Expected ${plan.label} key expired at boundary", expired.isValid)
                assertTrue(expired.isExpired)
            } else {
                val farFuture = com.example.license.LicenseManager.validateKey(key, activatedAtMs = now, nowMs = now + 3650L * 86_400_000L)
                assertTrue("Lifetime key must remain valid indefinitely", farFuture.isValid)
            }

            // Tampering one character in signature must fail validation
            val tampered = key.dropLast(1) + if (key.last() == 'A') 'B' else 'A'
            assertNull(com.example.license.LicenseManager.parseDuration(tampered))
            val tamperedStatus = com.example.license.LicenseManager.validateKey(tampered, activatedAtMs = now, nowMs = now)
            assertFalse(tamperedStatus.isValid)
        }
    }

    @Test
    fun `grabmail domains and all 26 sticky mail proxies validate cleanly with ON OFF toggle`() {
        val client = TempMailClient()
        assertFalse("Fake llsz.xyz domain must not be accepted", client.isTempMailDomain("meta1234@llsz.xyz"))
        assertFalse("Legacy mailto.plus domain must be replaced by GrabMail", client.isTempMailDomain("alexmiller1024@mailto.plus"))
        assertFalse("Legacy fextemp.com domain must be replaced by GrabMail", client.isTempMailDomain("sarahclark2048@fextemp.com"))
        assertTrue(client.isTempMailDomain("alexmiller1024@grabmail.io"))
        assertTrue(client.isTempMailDomain("sarahclark2048@mixozia.com"))
        assertTrue(client.isTempMailDomain("noahwalker3096@linqmail.com"))
        assertFalse(client.isTempMailDomain("user@hotmail.com"))

        assertEquals(26, client.proxyCount())
        assertTrue(client.isProxyEnabled())
        client.proxyPool.proxies.forEach { entry ->
            assertTrue(entry.host.isNotBlank())
            assertTrue(entry.port in 1..65535)
            assertTrue(entry.username.isNotBlank())
            assertTrue(entry.password.isNotBlank())
        }
        client.setProxyEnabled(false)
        assertFalse(client.isProxyEnabled())
        assertNull(client.proxyPool.currentStickyProxy("alexmiller1024@grabmail.io"))
        client.setProxyEnabled(true)
        assertNotNull(client.proxyPool.currentStickyProxy("alexmiller1024@grabmail.io"))

        repeat(20) {
            val caPhone = Country2Fa.CA.generatePhone()
            assertEquals(10, caPhone.length)
            assertTrue(caPhone.all { it.isDigit() })
            assertEquals("+1", Country2Fa.CA.dialCode)
        }
    }

    @Test
    fun `admin access policy strictly allows verified authorized admin emails and rejects users or unverified accounts`() {
        assertTrue(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin("rkantitalukder@gmail.com", emailVerified = true))
        assertTrue(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin(" RkantiTalukder@gmail.com ", emailVerified = true))
        assertTrue(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin("sarkershraboni28@gmail.com", emailVerified = true))
        assertFalse(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin("rkantitalukder@gmail.com", emailVerified = false))
        assertFalse(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin("sarkershraboni28@gmail.com", emailVerified = false))
        assertFalse(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin("normaluser@gmail.com", emailVerified = true))
        assertFalse(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin("", emailVerified = true))
        assertFalse(com.example.auth.AdminAccessPolicy.isAuthorizedAdmin(null, emailVerified = true))
    }
}
