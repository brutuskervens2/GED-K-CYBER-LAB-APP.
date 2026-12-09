package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

const val BOOTSTRAPPED_ADMIN_EMAIL = "brutuskervens2@gmail.com"

enum class UserRole {
    USER, ANALYST, ADMIN;

    companion object {
        fun fromRaw(raw: String?): UserRole =
            entries.firstOrNull { it.name == raw } ?: USER
    }
}

enum class AccountStatus {
    PENDING, ACTIVE, SUSPENDED, BLOCKED;

    companion object {
        fun fromRaw(raw: String?): AccountStatus =
            entries.firstOrNull { it.name == raw } ?: PENDING
    }
}

enum class LabType(val label: String) {
    MOBILE_APK("Mobile APK"),
    MALWARE_STATIC("Malware Lab"),
    NETWORK_DIAG("Network Lab"),
    WEB_API("Web / API Lab");

    companion object {
        fun fromRaw(raw: String?): LabType =
            entries.firstOrNull { it.name == raw } ?: MOBILE_APK
    }
}

enum class RiskLevel {
    INFO, LOW, MEDIUM, HIGH, CRITICAL;

    companion object {
        fun fromRaw(raw: String?): RiskLevel =
            entries.firstOrNull { it.name == raw } ?: INFO
    }
}

enum class CaseStatus {
    OPEN, IN_REVIEW, CLOSED;

    companion object {
        fun fromRaw(raw: String?): CaseStatus =
            entries.firstOrNull { it.name == raw } ?: OPEN
    }
}

enum class IntegrityStatus {
    VERIFIED, PENDING_CHECK, MISMATCH;

    companion object {
        fun fromRaw(raw: String?): IntegrityStatus =
            entries.firstOrNull { it.name == raw } ?: PENDING_CHECK
    }
}

enum class DevicePlatform {
    ANDROID, IOS, WINDOWS, LINUX, MACOS, IOT;

    companion object {
        fun fromRaw(raw: String?): DevicePlatform =
            entries.firstOrNull { it.name == raw } ?: ANDROID
    }
}

enum class ConnectionStatus {
    ONLINE, OFFLINE, PAUSED;

    companion object {
        fun fromRaw(raw: String?): ConnectionStatus =
            entries.firstOrNull { it.name == raw } ?: ONLINE
    }
}

enum class KerryReviewStatus {
    UNREAD, REVIEWED, FLAGGED;

    companion object {
        fun fromRaw(raw: String?): KerryReviewStatus =
            entries.firstOrNull { it.name == raw } ?: UNREAD
    }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val fullName: String = "",
    val username: String = "",
    val email: String = "",
    val phone: String = "",
    val role: String = UserRole.USER.name,
    val status: String = AccountStatus.PENDING.name,
    val notificationsEnabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val parsedRole: UserRole get() = UserRole.fromRaw(role)
    val parsedStatus: AccountStatus get() = AccountStatus.fromRaw(status)
}

@Keep
@IgnoreExtraProperties
data class ClientRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val organization: String = "",
    val email: String = "",
    val phone: String = "",
    val sector: String = "",
    val status: String = "ACTIVE",
    val notes: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class MonitoredDevice(
    @DocumentId val id: String = "",
    val userId: String = "",
    val clientId: String? = null,
    val deviceName: String = "",
    val platform: String = DevicePlatform.ANDROID.name,
    val osVersion: String = "",
    val model: String = "",
    val connectionStatus: String = ConnectionStatus.ONLINE.name,
    val consentGranted: Boolean = true,
    val consentText: String? = null,
    val notes: String? = null,
    @ServerTimestamp val lastHeartbeat: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class SecurityAnalysisRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val labType: String = LabType.MOBILE_APK.name,
    val targetName: String = "",
    val riskLevel: String = RiskLevel.INFO.name,
    val sha256: String? = null,
    val md5: String? = null,
    val summary: String = "",
    val findings: List<String> = emptyList(),
    val details: String? = null,
    val authorizedConfirmed: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ForensicCase(
    @DocumentId val id: String = "",
    val userId: String = "",
    val caseNumber: String = "",
    val title: String = "",
    val leadInvestigator: String = "",
    val status: String = CaseStatus.OPEN.name,
    val notes: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ForensicEvidence(
    @DocumentId val id: String = "",
    val userId: String = "",
    val caseId: String = "",
    val fileName: String = "",
    val mimeType: String = "",
    val fileSizeBytes: Long = 0L,
    val sha256Hash: String = "",
    val md5Hash: String = "",
    val integrityStatus: String = IntegrityStatus.VERIFIED.name,
    val custodyNotes: String? = null,
    @ServerTimestamp val lastVerifiedAt: Timestamp? = null,
    @ServerTimestamp val collectedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class KerryMessageRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val userFullName: String = "",
    val username: String = "",
    val userEmail: String = "",
    val userPhone: String = "",
    val conversationId: String = "",
    val prompt: String = "",
    val response: String = "",
    val languageCode: String = "auto",
    val reviewStatus: String = KerryReviewStatus.UNREAD.name,
    val reviewedByAdmin: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class SecurityAlert(
    @DocumentId val id: String = "",
    val userId: String = "",
    val severity: String = RiskLevel.INFO.name,
    val category: String = "",
    val title: String = "",
    val message: String = "",
    val acknowledged: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AuditLog(
    @DocumentId val id: String = "",
    val actorUid: String = "",
    val actorEmail: String = "",
    val action: String = "",
    val targetType: String = "",
    val targetId: String = "",
    val details: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)
