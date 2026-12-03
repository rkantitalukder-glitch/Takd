package com.example.data

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.license.LicenseDuration
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

@Keep
@IgnoreExtraProperties
data class CloudLicense(
    @DocumentId val id: String = "",
    val keyCode: String = "",
    val plan: String = "",
    val durationDays: Long = 0L,
    val status: String = "unused",
    val maxDevices: Long = 1L,
    val boundDeviceIds: List<String> = emptyList(),
    val ownerUid: String = "",
    val ownerEmail: String = "",
    val createdByUid: String = "",
    val expiresAtEpochMs: Long = 0L,
    val note: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun resolvedDuration(): LicenseDuration? = LicenseDuration.fromCode(plan)
        ?: if (plan.equals("LIFETIME", ignoreCase = true)) LicenseDuration.LIFETIME else null
}

sealed interface CloudActivationResult {
    data class Activated(val license: CloudLicense) : CloudActivationResult
    data object NotFoundInCloud : CloudActivationResult
    data class Rejected(val reason: String) : CloudActivationResult
    data class CloudUnavailable(val message: String) : CloudActivationResult
}

sealed interface CloudLicenseState {
    data class Valid(val license: CloudLicense) : CloudLicenseState
    data object Deleted : CloudLicenseState
    data class Revoked(val reason: String) : CloudLicenseState
    data class Unavailable(val message: String) : CloudLicenseState
}

open class LicenseRepository(
    private val db: FirebaseFirestore?,
    private val authProvider: () -> FirebaseAuth? = { runCatching { Firebase.auth }.getOrNull() }
) {
    constructor(context: Context) : this(
        db = try {
            val appCtx = context.applicationContext
            FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
        } catch (e: Exception) {
            Log.w(TAG, "Firestore instance unavailable in current environment: ${e.message}")
            null
        }
    )

    open fun observeLicenseStatus(
        keyCode: String,
        deviceId: String,
        uid: String
    ): Flow<CloudLicenseState> {
        val firestore = db ?: return flowOf(CloudLicenseState.Unavailable("Cloud database unavailable."))
        if (keyCode.isBlank() || uid.isBlank()) {
            return flowOf(CloudLicenseState.Unavailable("No active license or user."))
        }
        val path = "$COL_LICENSES/$keyCode"
        val safeDevice = deviceId.trim().take(128).ifBlank { "android-device" }
        return firestore.collection(COL_LICENSES)
            .document(keyCode)
            .snapshots()
            .map { snapshot ->
                if (!snapshot.exists()) {
                    if (snapshot.metadata.hasPendingWrites()) {
                        CloudLicenseState.Unavailable("Pending local sync")
                    } else {
                        CloudLicenseState.Deleted
                    }
                } else {
                    val license = snapshot.toObject(
                        CloudLicense::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ) ?: return@map CloudLicenseState.Revoked("Corrupted cloud license record.")
                    when {
                        license.status.equals("revoked", ignoreCase = true) ->
                            CloudLicenseState.Revoked("License key was revoked by Admin.")
                        license.ownerUid.isNotBlank() && license.ownerUid != uid ->
                            CloudLicenseState.Revoked("License key is bound to another account.")
                        license.status.equals("active", ignoreCase = true) &&
                            license.boundDeviceIds.isNotEmpty() &&
                            !license.boundDeviceIds.contains(safeDevice) ->
                            CloudLicenseState.Revoked("This device was removed from the license.")
                        license.expiresAtEpochMs > 0L && System.currentTimeMillis() >= license.expiresAtEpochMs ->
                            CloudLicenseState.Revoked("Cloud license key has expired.")
                        else -> CloudLicenseState.Valid(license)
                    }
                }
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                if (authProvider()?.currentUser?.uid == uid) {
                    handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                }
                if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    emit(CloudLicenseState.Revoked("License access revoked or claimed by another user."))
                } else {
                    emit(CloudLicenseState.Unavailable(error.localizedMessage ?: "Cloud check skipped"))
                }
            }
    }

    fun observeAdminDocExists(uid: String): Flow<Boolean> {
        val firestore = db ?: return flowOf(false)
        if (uid.isBlank()) return flowOf(false)
        val path = "$COL_ADMINS/$uid"
        return firestore.collection(COL_ADMINS)
            .document(uid)
            .snapshots()
            .map { snapshot -> snapshot.exists() }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                if (authProvider()?.currentUser?.uid == uid) {
                    handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                }
                emit(false)
            }
    }

    fun observeAllLicenses(): Flow<List<CloudLicense>> {
        val firestore = db ?: return flowOf(emptyList())
        return firestore.collection(COL_LICENSES)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(
                    CloudLicense::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
            }
    }

    suspend fun createLicenseKey(
        keyCode: String,
        duration: LicenseDuration,
        maxDevices: Int,
        note: String,
        adminUid: String
    ): Result<Unit> {
        val firestore = db ?: return Result.failure(IllegalStateException("Cloud database not initialized."))
        val path = "$COL_LICENSES/$keyCode"
        return try {
            val currentUid = authProvider()?.currentUser?.uid ?: adminUid
            require(currentUid.isNotBlank()) { "Admin must be signed in with Google." }
            require(keyCode.length in 8..64) { "Invalid key length." }
            val boundedDevices = maxDevices.coerceIn(1, 10).toLong()
            val durationDays = when (duration) {
                LicenseDuration.DAYS_7 -> 7L
                LicenseDuration.DAYS_15 -> 15L
                LicenseDuration.DAYS_30 -> 30L
                LicenseDuration.TEN_MINUTES,
                LicenseDuration.TWENTY_MINUTES,
                LicenseDuration.LIFETIME -> 0L
            }
            val cleanNote = note.trim().take(120).ifBlank { null }
            val payload = mapOf(
                "keyCode" to keyCode,
                "plan" to duration.code,
                "durationDays" to durationDays,
                "status" to "unused",
                "maxDevices" to boundedDevices,
                "boundDeviceIds" to emptyList<String>(),
                "ownerUid" to "",
                "ownerEmail" to "",
                "createdByUid" to currentUid,
                "expiresAtEpochMs" to 0L,
                "note" to cleanNote,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            firestore.collection(COL_LICENSES)
                .document(keyCode)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    open suspend fun activateCloudLicense(
        normalizedKey: String,
        deviceId: String,
        uid: String,
        email: String,
        duration: LicenseDuration,
        nowMs: Long = System.currentTimeMillis()
    ): CloudActivationResult {
        val firestore = db ?: return CloudActivationResult.CloudUnavailable("Cloud database unavailable.")
        if (uid.isBlank()) {
            return CloudActivationResult.Rejected("Please sign in with Google before activating a license key.")
        }
        val docRef = firestore.collection(COL_LICENSES).document(normalizedKey)
        return try {
            val snap = docRef.get().await()
            if (!snap.exists()) {
                return CloudActivationResult.NotFoundInCloud
            }
            val license = snap.toObject(
                CloudLicense::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return CloudActivationResult.Rejected("Corrupted cloud license record.")

            when (license.status) {
                "revoked" -> CloudActivationResult.Rejected("This license key has been revoked by Admin.")
                "unused" -> {
                    val computedExpiry = duration.durationMs?.let { nowMs + it } ?: 0L
                    val safeDevice = deviceId.trim().take(128).ifBlank { "android-device" }
                    docRef.update(
                        mapOf(
                            "status" to "active",
                            "ownerUid" to uid,
                            "ownerEmail" to email.trim().take(254),
                            "boundDeviceIds" to listOf(safeDevice),
                            "expiresAtEpochMs" to computedExpiry,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                    CloudActivationResult.Activated(
                        license.copy(
                            status = "active",
                            ownerUid = uid,
                            ownerEmail = email.trim(),
                            boundDeviceIds = listOf(safeDevice),
                            expiresAtEpochMs = computedExpiry
                        )
                    )
                }
                "active" -> {
                    if (license.ownerUid.isNotBlank() && license.ownerUid != uid) {
                        return CloudActivationResult.Rejected("This key is already bound to another Google account.")
                    }
                    if (license.expiresAtEpochMs > 0L && nowMs >= license.expiresAtEpochMs) {
                        return CloudActivationResult.Rejected("Cloud license key has expired.")
                    }
                    val safeDevice = deviceId.trim().take(128).ifBlank { "android-device" }
                    val existingDevices = license.boundDeviceIds
                    if (safeDevice !in existingDevices) {
                        if (existingDevices.size >= license.maxDevices.toInt()) {
                            return CloudActivationResult.Rejected(
                                "Device limit reached (${existingDevices.size}/${license.maxDevices})."
                            )
                        }
                        val updatedDevices = existingDevices + safeDevice
                        docRef.update(
                            mapOf(
                                "boundDeviceIds" to updatedDevices,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                        CloudActivationResult.Activated(license.copy(boundDeviceIds = updatedDevices))
                    } else {
                        CloudActivationResult.Activated(license)
                    }
                }
                else -> CloudActivationResult.Rejected("Unsupported license status: ${license.status}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                CloudActivationResult.Rejected("This key is claimed by another account or restricted by Admin.")
            } else {
                CloudActivationResult.CloudUnavailable(e.localizedMessage ?: "Cloud check skipped")
            }
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            CloudActivationResult.CloudUnavailable(e.localizedMessage ?: "Cloud check skipped")
        }
    }

    suspend fun revokeLicense(keyCode: String): Result<Unit> {
        val firestore = db ?: return Result.failure(IllegalStateException("Cloud database not initialized."))
        val path = "$COL_LICENSES/$keyCode"
        return try {
            firestore.collection(COL_LICENSES)
                .document(keyCode)
                .update(
                    mapOf(
                        "status" to "revoked",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteLicense(keyCode: String): Result<Unit> {
        val firestore = db ?: return Result.failure(IllegalStateException("Cloud database not initialized."))
        val path = "$COL_LICENSES/$keyCode"
        return try {
            firestore.collection(COL_LICENSES)
                .document(keyCode)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    companion object {
        private const val TAG = "LicenseRepo"
        const val COL_LICENSES = "licenses"
        const val COL_ADMINS = "admins"
    }
}
