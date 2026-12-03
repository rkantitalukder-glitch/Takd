package com.example.data

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.model.TelegramChannelConfig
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
data class FirestoreTelegramConfig(
    @DocumentId val id: String = "",
    val channelTitle: String = "",
    val channelUrl: String = "",
    val description: String = "",
    val requireJoinBeforeRun: Boolean = false,
    val updatedByUid: String = "",
    @ServerTimestamp val updatedAt: Timestamp? = null
)

class TelegramConfigRepository(
    private val db: FirebaseFirestore? = null,
    private val authProvider: () -> FirebaseAuth? = { runCatching { Firebase.auth }.getOrNull() }
) {
    constructor(context: Context) : this(
        db = try {
            val appCtx = context.applicationContext
            FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
        } catch (e: Exception) {
            Log.w(TAG, "Firestore unavailable for TelegramConfigRepository: ${e.message}")
            null
        }
    )

    companion object {
        private const val TAG = "TelegramRepo"
        private const val COL_APP_CONFIG = "app_config"
        private const val DOC_TELEGRAM = "telegram"
        val DEFAULT_TELEGRAM_CONFIG = TelegramChannelConfig(
            id = DOC_TELEGRAM,
            channelTitle = "AutoTask Official Channel",
            channelUrl = "https://t.me/rsmarketin",
            description = "Join our Telegram channel for latest APK updates & support.",
            requireJoinBeforeRun = false
        )
    }

    fun observeTelegramConfig(userId: String = ""): Flow<TelegramChannelConfig> {
        val firestore = db
        if (firestore == null || userId.isBlank()) {
            return flowOf(DEFAULT_TELEGRAM_CONFIG)
        }
        val path = "$COL_APP_CONFIG/$DOC_TELEGRAM"
        return firestore.collection(COL_APP_CONFIG)
            .document(DOC_TELEGRAM)
            .snapshots()
            .map { snapshot ->
                if (!snapshot.exists()) {
                    DEFAULT_TELEGRAM_CONFIG
                } else {
                    val dto = snapshot.toObject(
                        FirestoreTelegramConfig::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                    if (dto == null || dto.channelTitle.isBlank()) {
                        DEFAULT_TELEGRAM_CONFIG
                    } else {
                        TelegramChannelConfig(
                            id = dto.id.ifBlank { DOC_TELEGRAM },
                            channelTitle = dto.channelTitle,
                            channelUrl = dto.channelUrl,
                            description = dto.description,
                            requireJoinBeforeRun = dto.requireJoinBeforeRun,
                            updatedByUid = dto.updatedByUid
                        )
                    }
                }
            }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                if (authProvider()?.currentUser?.uid == userId) {
                    handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                }
                emit(DEFAULT_TELEGRAM_CONFIG)
            }
    }

    suspend fun saveTelegramConfig(
        title: String,
        url: String,
        description: String,
        requireJoinBeforeRun: Boolean,
        adminUid: String
    ): Result<Unit> {
        val firestore = db ?: return Result.failure(IllegalStateException("Cloud database not initialized."))
        val path = "$COL_APP_CONFIG/$DOC_TELEGRAM"
        return try {
            val uid = authProvider()?.currentUser?.uid ?: adminUid
            require(uid.isNotBlank()) { "Admin must be signed in." }
            val cleanTitle = title.trim().take(80)
            require(cleanTitle.isNotEmpty()) { "Channel title is required." }
            val normalizedUrl = TelegramChannelConfig.normalizeTelegramUrl(url).ifBlank { url.trim() }.take(200)
            val cleanDesc = description.trim().take(240)
            val payload = mapOf(
                "channelTitle" to cleanTitle,
                "channelUrl" to normalizedUrl,
                "description" to cleanDesc,
                "requireJoinBeforeRun" to requireJoinBeforeRun,
                "updatedByUid" to uid,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            firestore.collection(COL_APP_CONFIG)
                .document(DOC_TELEGRAM)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }
}
