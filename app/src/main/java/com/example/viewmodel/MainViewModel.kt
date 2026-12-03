package com.example.viewmodel

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.auth.AdminAccessPolicy
import com.example.auth.AuthenticatedUser
import com.example.automation.TabThreadPool
import com.example.automation.TempMailClient
import com.example.automation.WebViewAutomationEngine
import com.example.data.CloudActivationResult
import com.example.data.CloudLicense
import com.example.data.CloudLicenseState
import com.example.data.LicenseRepository
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.extensions.ExtensionManager
import com.example.extensions.InstalledExtension
import com.example.license.LicenseDuration
import com.example.license.LicenseManager
import com.example.license.LicenseStatus
import com.example.license.StoredLicenseRecord
import com.example.model.AutomationLogEntry
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.SavedAccountRecord
import com.example.model.TelegramChannelConfig
import com.example.model.UiState
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(
    val deviceId: String,
    private val telegramConfigRepository: TelegramConfigRepository,
    private val localAccountStore: LocalAccountStore,
    val extensionManager: ExtensionManager,
    val currentUser: AuthenticatedUser = AuthenticatedUser(),
    private val licenseRepository: LicenseRepository? = null
) : ViewModel() {

    private val _activeTabIndex = MutableStateFlow(0)
    val activeTabIndex: StateFlow<Int> = _activeTabIndex.asStateFlow()

    private val _tabStates = MutableStateFlow(
        List(TAB_COUNT) { idx -> RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}") }
    )
    val tabStates: StateFlow<List<RunnerTabUiState>> = _tabStates.asStateFlow()

    val anyTabRunning: StateFlow<Boolean> = _tabStates
        .map { tabs -> tabs.any { it.isRunning } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val totalCompletedCount: StateFlow<Int> = _tabStates
        .map { tabs -> tabs.sumOf { it.completedCount } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _tabWebViewEpochs = MutableStateFlow(List(TAB_COUNT) { 0 })
    val tabWebViewEpochs: StateFlow<List<Int>> = _tabWebViewEpochs.asStateFlow()

    private var logSequence = 0L
    private val tabJobs = arrayOfNulls<Job>(TAB_COUNT)
    private var batchStartJob: Job? = null

    private val sharedTempMailClient = TempMailClient()
    private val tabThreadPool = TabThreadPool(TAB_COUNT)

    private val engines: List<WebViewAutomationEngine> = List(TAB_COUNT) { idx ->
        WebViewAutomationEngine(
            tempMailClient = sharedTempMailClient,
            profileName = "autotask_tab_${idx + 1}",
            allowSharedCookieWipe = {
                _tabStates.value.withIndex().none { (otherIdx, st) ->
                    otherIdx != idx &&
                        st.isRunning &&
                        st.currentStep != AutomationStep.OPEN_META &&
                        st.currentStep != AutomationStep.STARTING &&
                        st.currentStep != AutomationStep.CLEAR_AND_NEXT
                }
            },
            onRequestWebViewRebuild = { requestWebViewRebuild(idx) },
            tabDispatcher = tabThreadPool.dispatcherForTab(idx)
        )
    }

    private val hasAdminDoc: StateFlow<Boolean> = (
        licenseRepository?.observeAdminDocExists(currentUser.uid) ?: flowOf(false)
        ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isAdmin: StateFlow<Boolean> = hasAdminDoc
        .map { docExists -> AdminAccessPolicy.isAuthorizedAdmin(currentUser, docExists) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AdminAccessPolicy.isAuthorizedAdmin(currentUser, hasAdminDoc = false)
        )

    val issuedLicensesState: StateFlow<UiState<List<CloudLicense>>> = isAdmin
        .flatMapLatest { admin ->
            val repo = licenseRepository
            if (!admin || repo == null) {
                flowOf<UiState<List<CloudLicense>>>(UiState.Success(emptyList()))
            } else {
                repo.observeAllLicenses()
                    .map<List<CloudLicense>, UiState<List<CloudLicense>>> { UiState.Success(it) }
                    .catch { error ->
                        val firestoreError = generateSequence(error) { it.cause }
                            .filterIsInstance<FirebaseFirestoreException>()
                            .firstOrNull()
                        if (firestoreError == null && error is CancellationException) throw error
                        val rootError = firestoreError ?: error
                        emit(UiState.Error(rootError.localizedMessage ?: "Failed to load issued licenses"))
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = if (AdminAccessPolicy.isAuthorizedAdmin(currentUser)) UiState.Loading else UiState.Success(emptyList())
        )

    val savedPassword: StateFlow<String> = localAccountStore.accountPassword
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val selectedCountry: StateFlow<Country2Fa> = localAccountStore.selectedCountry
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Country2Fa.BD)

    val joinedTelegramUrl: StateFlow<String> = localAccountStore.joinedTelegramUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val telegramConfig: StateFlow<TelegramChannelConfig> =
        telegramConfigRepository.observeTelegramConfig(currentUser.uid)
            .catch { emit(TelegramChannelRepositoryFallback) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TelegramChannelRepositoryFallback)

    val hasJoinedTelegramChannel: StateFlow<Boolean> = combine(
        telegramConfig,
        joinedTelegramUrl
    ) { config, joinedUrl ->
        val currentUrl = config.normalizedJoinUrl()
        currentUrl.isNotBlank() && joinedUrl.equals(currentUrl, ignoreCase = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val savedAccounts: StateFlow<List<SavedAccountRecord>> = localAccountStore.savedAccounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _mailProxyEnabled = MutableStateFlow(true)
    val mailProxyEnabled: StateFlow<Boolean> = _mailProxyEnabled.asStateFlow()

    @Volatile
    private var hasLocalProxyOverride = false

    val extensions: StateFlow<List<InstalledExtension>> = extensionManager.extensions

    private val _extensionNotice = MutableStateFlow<Pair<String, Boolean>?>(null)
    val extensionNotice: StateFlow<Pair<String, Boolean>?> = _extensionNotice.asStateFlow()

    private val _isImportingExtension = MutableStateFlow(false)
    val isImportingExtension: StateFlow<Boolean> = _isImportingExtension.asStateFlow()

    private val _activeLicenseRecord = MutableStateFlow(StoredLicenseRecord())
    private val _generatedLicenseKey = MutableStateFlow<String?>(null)
    val generatedLicenseKey: StateFlow<String?> = _generatedLicenseKey.asStateFlow()

    private val _licenseNotice = MutableStateFlow<Pair<String, Boolean>?>(null)
    val licenseNotice: StateFlow<Pair<String, Boolean>?> = _licenseNotice.asStateFlow()

    private val licenseTickerMs = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(1_000L)
        }
    }

    val licenseStatus: StateFlow<LicenseStatus> = combine(
        _activeLicenseRecord,
        licenseTickerMs
    ) { record, nowMs ->
        evaluateLicenseRecord(record, nowMs)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        LicenseStatus(isValid = false, errorMessage = "Activate a valid license key to unlock automation.")
    )

    @Volatile
    private var hasLocalLicenseOverride = false

    init {
        viewModelScope.launch {
            extensionManager.ensureDefaultExtensionsSeeded()
        }
        viewModelScope.launch {
            extensionManager.revision.drop(1).collect {
                engines.forEach { it.refreshExtensionScripts() }
            }
        }
        viewModelScope.launch {
            localAccountStore.mailProxyEnabled
                .catch { /* preserve default on read error */ }
                .collect { persistedEnabled ->
                    if (!hasLocalProxyOverride) {
                        _mailProxyEnabled.value = persistedEnabled
                        sharedTempMailClient.setProxyEnabled(persistedEnabled)
                    }
                }
        }
        viewModelScope.launch {
            localAccountStore.activeLicenseRecord
                .catch { /* preserve current memory state on read error */ }
                .collect { persisted ->
                    val current = _activeLicenseRecord.value
                    if (!hasLocalLicenseOverride) {
                        _activeLicenseRecord.value = persisted
                    } else if (persisted.key == current.key && persisted.history.size >= current.history.size) {
                        _activeLicenseRecord.value = persisted
                    }
                }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(1_000L)
                val status = currentLicenseStatus()
                if (!status.isValid && _tabStates.value.any { it.isRunning }) {
                    stopAllTabs()
                    val msg = status.errorMessage ?: "License expired — automation stopped."
                    _licenseNotice.value = msg to true
                    appendTabLog(_activeTabIndex.value, msg, isError = true)
                }
            }
        }
        val repo = licenseRepository
        if (repo != null && currentUser.isSignedIn) {
            viewModelScope.launch {
                _activeLicenseRecord
                    .map { it.key.trim() }
                    .distinctUntilChanged()
                    .flatMapLatest { activeKey ->
                        if (activeKey.isBlank()) {
                            flowOf<CloudLicenseState>(CloudLicenseState.Unavailable("No active license"))
                        } else {
                            repo.observeLicenseStatus(
                                keyCode = activeKey,
                                deviceId = deviceId,
                                uid = currentUser.uid
                            )
                        }
                    }
                    .collect { cloudState ->
                        when (cloudState) {
                            is CloudLicenseState.Deleted -> {
                                revokeLocalLicenseAndStop("License key was deleted by Admin — automation stopped.")
                            }
                            is CloudLicenseState.Revoked -> {
                                revokeLocalLicenseAndStop(cloudState.reason)
                            }
                            is CloudLicenseState.Valid,
                            is CloudLicenseState.Unavailable -> Unit
                        }
                    }
            }
        }
    }

    private suspend fun revokeLocalLicenseAndStop(reason: String) {
        stopAllTabs()
        hasLocalLicenseOverride = true
        val prev = _activeLicenseRecord.value
        _activeLicenseRecord.value = StoredLicenseRecord(history = prev.history)
        _licenseNotice.value = reason to true
        appendTabLog(_activeTabIndex.value, reason, isError = true)
        localAccountStore.clearActivatedLicense()
    }

    private fun isCurrentlyAdmin(): Boolean =
        isAdmin.value || AdminAccessPolicy.isAuthorizedAdmin(currentUser, hasAdminDoc.value)

    private fun evaluateLicenseRecord(
        record: StoredLicenseRecord,
        nowMs: Long = System.currentTimeMillis()
    ): LicenseStatus {
        if (record.key.isBlank()) {
            return LicenseStatus(
                isValid = false,
                isExpired = false,
                errorMessage = "Activate a valid license key to unlock automation."
            )
        }
        val firstActivated = record.history[record.key] ?: record.activatedAtMs
        return LicenseManager.validateKey(record.key, firstActivated, nowMs)
    }

    fun currentLicenseStatus(nowMs: Long = System.currentTimeMillis()): LicenseStatus =
        evaluateLicenseRecord(_activeLicenseRecord.value, nowMs)

    fun generateLicenseKey(
        duration: LicenseDuration,
        maxDevices: Int = 2,
        note: String = ""
    ): String {
        if (!isCurrentlyAdmin()) {
            _licenseNotice.value = "Admin access denied: verified Admin email required." to true
            return ""
        }
        val key = LicenseManager.generateKey(duration)
        _generatedLicenseKey.value = key
        _licenseNotice.value = "Generated ${duration.label} key: $key" to false
        val repo = licenseRepository
        if (repo != null && currentUser.isSignedIn) {
            viewModelScope.launch {
                val res = repo.createLicenseKey(
                    keyCode = key,
                    duration = duration,
                    maxDevices = maxDevices,
                    note = note,
                    adminUid = currentUser.uid
                )
                res.onFailure { err ->
                    _licenseNotice.value = "Generated local key ($key), cloud sync pending: ${err.localizedMessage ?: "error"}" to true
                }
            }
        }
        return key
    }

    fun revokeCloudLicense(keyCode: String) {
        if (!isCurrentlyAdmin()) {
            _licenseNotice.value = "Admin access denied." to true
            return
        }
        val repo = licenseRepository ?: return
        viewModelScope.launch {
            repo.revokeLicense(keyCode)
                .onSuccess { _licenseNotice.value = "Revoked license $keyCode" to false }
                .onFailure { err -> _licenseNotice.value = (err.localizedMessage ?: "Failed to revoke key") to true }
        }
    }

    fun deleteCloudLicense(keyCode: String) {
        if (!isCurrentlyAdmin()) {
            _licenseNotice.value = "Admin access denied." to true
            return
        }
        val repo = licenseRepository ?: return
        viewModelScope.launch {
            repo.deleteLicense(keyCode)
                .onSuccess { _licenseNotice.value = "Deleted license $keyCode" to false }
                .onFailure { err -> _licenseNotice.value = (err.localizedMessage ?: "Failed to delete key") to true }
        }
    }

    fun saveTelegramConfig(title: String, url: String, description: String, requireJoin: Boolean) {
        if (!isCurrentlyAdmin()) {
            _licenseNotice.value = "Admin access denied." to true
            return
        }
        viewModelScope.launch {
            telegramConfigRepository.saveTelegramConfig(
                title = title,
                url = url,
                description = description,
                requireJoinBeforeRun = requireJoin,
                adminUid = currentUser.uid
            ).onSuccess {
                _licenseNotice.value = "Telegram channel config saved." to false
            }.onFailure { err ->
                _licenseNotice.value = (err.localizedMessage ?: "Failed to save Telegram config.") to true
            }
        }
    }

    fun activateLicenseKey(rawKey: String): Boolean {
        val normalized = LicenseManager.normalizeKey(rawKey)
        if (normalized.isBlank()) {
            _licenseNotice.value = "Please enter a valid license key." to true
            return false
        }
        val parsed = LicenseManager.parseDuration(normalized)
        if (parsed == null) {
            _licenseNotice.value = "Invalid or tampered license key." to true
            return false
        }
        val nowMs = System.currentTimeMillis()
        val prev = _activeLicenseRecord.value
        val firstActivated = prev.history[normalized] ?: nowMs
        val status = LicenseManager.validateKey(normalized, firstActivated, nowMs)
        if (!status.isValid) {
            _licenseNotice.value = (status.errorMessage ?: "License key has expired.") to true
            return false
        }
        val updatedHistory = prev.history.toMutableMap().apply {
            putIfAbsent(normalized, firstActivated)
        }
        hasLocalLicenseOverride = true
        _activeLicenseRecord.value = StoredLicenseRecord(
            key = normalized,
            activatedAtMs = firstActivated,
            history = updatedHistory
        )
        _licenseNotice.value = "Activated ${parsed.label} license (${status.formatRemaining(nowMs)})." to false
        appendTabLog(_activeTabIndex.value, "License activated: ${parsed.label} (${status.formatRemaining(nowMs)}).", isError = false)
        viewModelScope.launch {
            localAccountStore.saveActivatedLicense(normalized, firstActivated)
            val repo = licenseRepository
            if (repo != null && currentUser.isSignedIn) {
                when (
                    val cloudRes = repo.activateCloudLicense(
                        normalizedKey = normalized,
                        deviceId = deviceId,
                        uid = currentUser.uid,
                        email = currentUser.email,
                        duration = parsed,
                        nowMs = nowMs
                    )
                ) {
                    is CloudActivationResult.Rejected -> {
                        revokeLocalLicenseAndStop(cloudRes.reason)
                    }
                    is CloudActivationResult.NotFoundInCloud -> {
                        revokeLocalLicenseAndStop("License key was deleted or does not exist in cloud.")
                    }
                    is CloudActivationResult.Activated -> {
                        _licenseNotice.value = "Activated & verified ${parsed.label} license (${status.formatRemaining()})." to false
                    }
                    is CloudActivationResult.CloudUnavailable -> Unit
                }
            }
        }
        return true
    }

    fun deactivateLicense() {
        if (anyTabRunning.value) {
            stopAllTabs()
        }
        hasLocalLicenseOverride = true
        val prev = _activeLicenseRecord.value
        _activeLicenseRecord.value = StoredLicenseRecord(history = prev.history)
        _licenseNotice.value = "License deactivated on this device." to false
        viewModelScope.launch {
            localAccountStore.clearActivatedLicense()
        }
    }

    fun clearLicenseNotice() {
        _licenseNotice.value = null
    }

    fun importExtension(uri: Uri, displayName: String? = null) {
        viewModelScope.launch {
            _isImportingExtension.value = true
            try {
                val res = extensionManager.installFromUri(uri, displayName)
                res.onSuccess { ext ->
                    _extensionNotice.value = "Installed \"${ext.name}\" v${ext.version} across all 4 tabs." to false
                    appendTabLog(_activeTabIndex.value, "Extension installed: ${ext.name} v${ext.version} (active on all 4 tabs).", isError = false)
                }.onFailure { err ->
                    _extensionNotice.value = (err.localizedMessage ?: "Failed to install extension archive.") to true
                }
            } finally {
                _isImportingExtension.value = false
            }
        }
    }

    fun installBundledHalper() {
        viewModelScope.launch {
            _isImportingExtension.value = true
            try {
                val res = extensionManager.installBundledHalper()
                res.onSuccess { ext ->
                    _extensionNotice.value = "Installed \"${ext.name}\" v${ext.version} across all 4 tabs." to false
                    appendTabLog(_activeTabIndex.value, "Bundled extension installed: ${ext.name} v${ext.version}.", isError = false)
                }.onFailure { err ->
                    _extensionNotice.value = (err.localizedMessage ?: "Failed to install bundled extension.") to true
                }
            } finally {
                _isImportingExtension.value = false
            }
        }
    }

    fun toggleExtension(extId: String, enabled: Boolean) {
        viewModelScope.launch {
            extensionManager.toggleExtension(extId, enabled)
            val extName = extensions.value.firstOrNull { it.id == extId }?.name ?: extId
            _extensionNotice.value = (if (enabled) "Enabled \"$extName\" on all 4 tabs." else "Paused \"$extName\".") to false
            appendTabLog(_activeTabIndex.value, if (enabled) "Extension enabled on all 4 tabs: $extName" else "Extension disabled: $extName", isError = false)
        }
    }

    fun removeExtension(extId: String) {
        viewModelScope.launch {
            val extName = extensions.value.firstOrNull { it.id == extId }?.name ?: extId
            extensionManager.removeExtension(extId)
            _extensionNotice.value = "Removed \"$extName\"." to false
        }
    }

    fun clearExtensionNotice() {
        _extensionNotice.value = null
    }

    fun markTelegramChannelJoined(normalizedUrl: String) {
        if (normalizedUrl.isBlank()) return
        viewModelScope.launch {
            localAccountStore.markTelegramJoined(normalizedUrl)
            appendTabLog(_activeTabIndex.value, "Opened Telegram channel: $normalizedUrl", isError = false)
        }
    }

    fun selectTab(tabIndex: Int) {
        if (tabIndex in engines.indices) {
            _activeTabIndex.value = tabIndex
        }
    }

    fun setGridCompactMode(compact: Boolean) {
        engines.forEach { it.setGridCompactMode(compact) }
    }

    private fun requestWebViewRebuild(tabIndex: Int) {
        _tabWebViewEpochs.update { list ->
            list.mapIndexed { idx, epoch -> if (idx == tabIndex) epoch + 1 else epoch }
        }
    }

    fun attachWebView(tabIndex: Int, webView: WebView) {
        val engine = engines.getOrNull(tabIndex) ?: return
        engine.attachWebView(
            wv = webView,
            onUrlChanged = { url ->
                updateTab(tabIndex) { it.copy(currentWebUrl = url) }
            },
            onRendererGone = {
                appendTabLog(tabIndex, "WebView renderer restarted by OS; recovering cleanly...", isError = true)
                requestWebViewRebuild(tabIndex)
            }
        )
        updateTab(tabIndex) { it.copy(isIsolatedProfile = engine.isProfileIsolated()) }
    }

    fun detachWebView(tabIndex: Int, webView: WebView) {
        engines.getOrNull(tabIndex)?.detachWebView(webView)
    }

    fun updatePassword(password: String) {
        viewModelScope.launch {
            localAccountStore.savePassword(password)
        }
    }

    fun updateCountry(country: Country2Fa) {
        viewModelScope.launch {
            localAccountStore.saveCountry(country)
        }
    }

    fun setMailProxyEnabled(enabled: Boolean) {
        hasLocalProxyOverride = true
        _mailProxyEnabled.value = enabled
        sharedTempMailClient.setProxyEnabled(enabled)
        appendTabLog(
            _activeTabIndex.value,
            if (enabled) {
                "Mail Proxy ON (${sharedTempMailClient.proxyCount()} sticky IPs for GrabMail.io)"
            } else {
                "Mail Proxy OFF (direct GrabMail.io connection)"
            },
            isError = false
        )
        viewModelScope.launch {
            localAccountStore.saveMailProxyEnabled(enabled)
        }
    }

    fun startTab(tabIndex: Int, passwordInput: String, country: Country2Fa) {
        if (tabIndex !in engines.indices) return
        if (_tabStates.value[tabIndex].isRunning) return

        val license = currentLicenseStatus()
        if (!license.isValid) {
            val errMsg = license.errorMessage ?: "Activate a valid license key before starting automation."
            _licenseNotice.value = errMsg to true
            appendTabLog(tabIndex, errMsg, isError = true)
            return
        }

        val cleanPwd = passwordInput.trim()
        if (cleanPwd.length < 6) {
            appendTabLog(tabIndex, "Password must be at least 6 characters before starting.", isError = true)
            return
        }

        val engine = engines[tabIndex]
        updateTab(tabIndex) {
            it.copy(
                isRunning = true,
                currentStep = AutomationStep.STARTING,
                lastError = null
            )
        }
        val isolationLabel = if (engine.isProfileIsolated()) "isolated profile" else "shared session"
        appendTabLog(
            tabIndex,
            "Tab ${tabIndex + 1} started [${engine.currentDeviceLabel()}] (${country.displayName} ${country.dialCode}, $isolationLabel).",
            isError = false
        )

        synchronized(tabJobs) {
            tabJobs[tabIndex]?.cancel()
            val launchedJob = viewModelScope.launch(tabThreadPool.dispatcherForTab(tabIndex)) {
                val currentJob = coroutineContext[Job]
                localAccountStore.savePassword(cleanPwd)
                localAccountStore.saveCountry(country)
                try {
                    engine.runAutomationLoop(
                        password = cleanPwd,
                        country = country,
                        onStepChanged = { step ->
                            updateTab(tabIndex) { it.copy(currentStep = step) }
                        },
                        onLog = { msg, err ->
                            appendTabLog(tabIndex, msg, err)
                        },
                        onAccountCompleted = { record ->
                            localAccountStore.upsertSavedAccount(record)
                            updateTab(tabIndex) { it.copy(completedCount = it.completedCount + 1) }
                        }
                    )
                } finally {
                    synchronized(tabJobs) {
                        if (tabJobs[tabIndex] === currentJob) {
                            tabJobs[tabIndex] = null
                            updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
                        }
                    }
                }
            }
            tabJobs[tabIndex] = launchedJob
        }
    }

    fun stopTab(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        engines[tabIndex].requestStop()
        synchronized(tabJobs) {
            tabJobs[tabIndex]?.cancel()
            tabJobs[tabIndex] = null
        }
        updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
        appendTabLog(tabIndex, "Tab ${tabIndex + 1} stopped by user.", isError = false)
    }

    fun startAllTabs(passwordInput: String, country: Country2Fa) {
        val license = currentLicenseStatus()
        if (!license.isValid) {
            val errMsg = license.errorMessage ?: "Activate a valid license key before starting automation."
            _licenseNotice.value = errMsg to true
            appendTabLog(_activeTabIndex.value, errMsg, isError = true)
            return
        }
        val cleanPwd = passwordInput.trim()
        if (cleanPwd.length < 6) {
            appendTabLog(_activeTabIndex.value, "Password must be at least 6 characters before starting.", isError = true)
            return
        }
        batchStartJob?.cancel()
        batchStartJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            for (idx in engines.indices) {
                if (!_tabStates.value[idx].isRunning) {
                    TabThreadPool.runOnUiThread {
                        startTab(idx, cleanPwd, country)
                    }
                    if (idx < engines.lastIndex) {
                        delay(TabThreadPool.STAGGERED_TAB_LAUNCH_DELAY_MS)
                    }
                }
            }
        }
    }

    fun stopAllTabs() {
        batchStartJob?.cancel()
        batchStartJob = null
        for (i in engines.indices) {
            val hasJob = synchronized(tabJobs) { tabJobs[i] != null }
            if (_tabStates.value[i].isRunning || hasJob) {
                stopTab(i)
            }
        }
    }

    fun wipeTabSession(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        if (_tabStates.value[tabIndex].isRunning) return
        viewModelScope.launch(tabThreadPool.dispatcher) {
            engines[tabIndex].wipeSessionAndCookies { msg ->
                appendTabLog(tabIndex, msg, isError = false)
            }
            updateTab(tabIndex) { it.copy(lastError = null) }
        }
    }

    fun clearTabLogs(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        updateTab(tabIndex) { it.copy(logs = emptyList()) }
    }

    fun clearSavedAccounts() {
        viewModelScope.launch {
            localAccountStore.clearSavedAccounts()
            appendTabLog(_activeTabIndex.value, "Cleared saved accounts from vault.", isError = false)
        }
    }

    private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private inline fun updateTab(tabIndex: Int, crossinline transform: (RunnerTabUiState) -> RunnerTabUiState) {
        _tabStates.update { current ->
            current.mapIndexed { idx, item ->
                if (idx == tabIndex) transform(item) else item
            }
        }
    }

    @Synchronized
    private fun appendTabLog(tabIndex: Int, message: String, isError: Boolean) {
        if (tabIndex !in engines.indices) return
        val ts = logTimeFormat.format(Date())
        val entry = AutomationLogEntry(
            id = ++logSequence,
            timestamp = ts,
            message = message,
            isError = isError
        )
        _tabStates.update { current ->
            current.mapIndexed { idx, tab ->
                if (idx != tabIndex) {
                    tab
                } else {
                    val updatedLogs = if (tab.logs.size >= 60) {
                        tab.logs.drop(tab.logs.size - 59) + entry
                    } else {
                        tab.logs + entry
                    }
                    tab.copy(
                        logs = updatedLogs,
                        lastError = if (isError) message else tab.lastError
                    )
                }
            }
        }
    }

    override fun onCleared() {
        batchStartJob?.cancel()
        synchronized(tabJobs) {
            for (i in tabJobs.indices) {
                tabJobs[i]?.cancel()
                tabJobs[i] = null
            }
        }
        engines.forEach { runCatching { it.dispose() } }
        tabThreadPool.shutdown()
        super.onCleared()
    }

    companion object {
        const val TAB_COUNT = 4
        private val TelegramChannelRepositoryFallback = TelegramConfigRepository.DEFAULT_TELEGRAM_CONFIG

        @SuppressLint("HardwareIds")
        fun resolveDeviceId(context: Context): String {
            val raw = Settings.Secure.getString(
                context.applicationContext.contentResolver,
                Settings.Secure.ANDROID_ID
            ) ?: "android-unknown"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }.take(20)
            return "DEV-$hex"
        }

        fun provideFactory(
            context: Context,
            currentUser: AuthenticatedUser = AuthenticatedUser()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                MainViewModel(
                    deviceId = resolveDeviceId(appContext),
                    telegramConfigRepository = TelegramConfigRepository(appContext),
                    localAccountStore = LocalAccountStore(appContext),
                    extensionManager = ExtensionManager.getInstance(appContext),
                    currentUser = currentUser,
                    licenseRepository = LicenseRepository(appContext)
                )
            }
        }
    }
}
