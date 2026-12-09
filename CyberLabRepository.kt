package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class CyberLabRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    private fun requireUserEmail(): String {
        return auth.currentUser?.email ?: "unknown@gedk.cyber"
    }

    private inline fun <reified T> Query.observeList(
        path: String,
        uidForLogging: String,
        crossinline sortKey: (T) -> Timestamp?
    ): Flow<List<T>> = flow {
        emitAll(
            snapshots()
                .map { snapshot ->
                    snapshot.toObjects(T::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { sortKey(it) ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uidForLogging) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    // --- USER PROFILE & ACCOUNT LIFECYCLE ---

    fun observeMyProfile(uid: String): Flow<UserProfile?> = flow {
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun registerUserProfile(
        fullName: String,
        username: String,
        phone: String
    ): Result<Unit> {
        var docPath = "users/unknown"
        return try {
            val uid = requireUserId()
            val user = auth.currentUser ?: error("Missing authenticated user")
            val email = user.email?.takeIf { it.isNotBlank() } ?: "$uid@google.local"
            val isBootstrapAdmin = user.isEmailVerified && email.equals(BOOTSTRAPPED_ADMIN_EMAIL, ignoreCase = true)

            val cleanName = fullName.trim().take(100)
            val cleanUsername = username.trim().replace(" ", "_").take(40)
            val cleanPhone = phone.trim().take(30)
            require(cleanName.length >= 2) { "Full name must be at least 2 characters." }
            require(cleanUsername.length >= 3) { "Username must be at least 3 characters." }
            require(cleanPhone.length >= 4) { "Phone number must be at least 4 characters." }

            docPath = "users/$uid"
            val payload = mapOf(
                "userId" to uid,
                "fullName" to cleanName,
                "username" to cleanUsername,
                "email" to email.take(150),
                "phone" to cleanPhone,
                "role" to if (isBootstrapAdmin) UserRole.ADMIN.name else UserRole.USER.name,
                "status" to if (isBootstrapAdmin) AccountStatus.ACTIVE.name else AccountStatus.PENDING.name,
                "notificationsEnabled" to true,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid).set(payload).await()
            logAuditInternal(
                action = "USER_REGISTERED",
                targetType = "user",
                targetId = uid,
                details = "Registered profile for $cleanUsername (${if (isBootstrapAdmin) "ADMIN" else "PENDING"})"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateMyProfile(
        fullName: String,
        username: String,
        phone: String,
        notificationsEnabled: Boolean
    ): Result<Unit> {
        var docPath = "users/unknown"
        return try {
            val uid = requireUserId()
            docPath = "users/$uid"
            val cleanName = fullName.trim().take(100)
            val cleanUsername = username.trim().replace(" ", "_").take(40)
            val cleanPhone = phone.trim().take(30)
            require(cleanName.length >= 2 && cleanUsername.length >= 3 && cleanPhone.length >= 4) {
                "Invalid profile field lengths."
            }
            db.collection("users").document(uid).update(
                mapOf(
                    "fullName" to cleanName,
                    "username" to cleanUsername,
                    "phone" to cleanPhone,
                    "notificationsEnabled" to notificationsEnabled,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- ADMIN USER MANAGEMENT ---

    fun observeAllUsers(uid: String): Flow<List<UserProfile>> =
        db.collection("users").observeList("users", uid) { it.createdAt }

    suspend fun updateUserStatusAndRole(
        targetUser: UserProfile,
        newStatus: AccountStatus,
        newRole: UserRole
    ): Result<Unit> {
        val docPath = "users/${targetUser.userId}"
        return try {
            val adminUid = requireUserId()
            db.collection("users").document(targetUser.userId).update(
                mapOf(
                    "status" to newStatus.name,
                    "role" to newRole.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            if (newRole == UserRole.ADMIN) {
                db.collection("admins").document(targetUser.userId).set(
                    mapOf(
                        "uid" to targetUser.userId,
                        "email" to targetUser.email,
                        "grantedBy" to adminUid,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                db.collection("admins").document(targetUser.userId).delete().await()
            }

            createSecurityAlertInternal(
                targetUid = targetUser.userId,
                severity = if (newStatus == AccountStatus.ACTIVE) RiskLevel.INFO else RiskLevel.MEDIUM,
                category = "ACCOUNT_STATUS",
                title = "Account Status Updated: ${newStatus.name}",
                message = "Your GED-K Cyber Lab account is now ${newStatus.name} with role ${newRole.name}."
            )
            logAuditInternal(
                action = "ADMIN_USER_UPDATE",
                targetType = "user",
                targetId = targetUser.userId,
                details = "Set ${targetUser.email} -> status=${newStatus.name}, role=${newRole.name}"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- CLIENTS ---

    fun observeClients(uid: String, isAdmin: Boolean): Flow<List<ClientRecord>> {
        val query = if (isAdmin) {
            db.collection("clients")
        } else {
            db.collection("clients").whereEqualTo("userId", uid)
        }
        return query.observeList("clients", uid) { it.updatedAt ?: it.createdAt }
    }

    suspend fun saveClient(
        name: String,
        organization: String,
        email: String,
        phone: String,
        sector: String,
        notes: String?
    ): Result<Unit> {
        var docPath = "clients"
        return try {
            val uid = requireUserId()
            val cleanName = name.trim().take(100)
            val cleanOrg = organization.trim().take(120)
            val cleanEmail = email.trim().take(150)
            val cleanPhone = phone.trim().take(30)
            val cleanSector = sector.trim().take(80)
            require(cleanName.length >= 2) { "Client name must be at least 2 characters." }
            require(cleanOrg.isNotBlank()) { "Organization is required." }
            require(cleanEmail.length >= 3) { "Valid email is required." }
            require(cleanPhone.length >= 4) { "Phone is required." }
            require(cleanSector.isNotBlank()) { "Sector is required." }

            val docRef = db.collection("clients").document()
            docPath = docRef.path
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "name" to cleanName,
                "organization" to cleanOrg,
                "email" to cleanEmail,
                "phone" to cleanPhone,
                "sector" to cleanSector,
                "status" to "ACTIVE",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            notes?.trim()?.takeIf { it.isNotEmpty() }?.let { payload["notes"] = it.take(1000) }
            docRef.set(payload).await()
            logAuditInternal("CLIENT_CREATED", "client", docRef.id, "Added client $cleanName ($cleanOrg)")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun toggleClientStatus(client: ClientRecord): Result<Unit> {
        val docPath = "clients/${client.id}"
        return try {
            requireUserId()
            val nextStatus = if (client.status == "ACTIVE") "INACTIVE" else "ACTIVE"
            db.collection("clients").document(client.id).update(
                mapOf("status" to nextStatus, "updatedAt" to FieldValue.serverTimestamp())
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- CONSENT-BASED DEVICE MONITORING ---

    fun observeDevices(uid: String, isAdmin: Boolean): Flow<List<MonitoredDevice>> {
        val query = if (isAdmin) {
            db.collection("devices")
        } else {
            db.collection("devices").whereEqualTo("userId", uid)
        }
        return query.observeList("devices", uid) { it.updatedAt ?: it.createdAt }
    }

    suspend fun registerDevice(
        deviceName: String,
        platform: DevicePlatform,
        osVersion: String,
        model: String,
        clientId: String?,
        consentGranted: Boolean,
        consentText: String,
        notes: String?
    ): Result<Unit> {
        var docPath = "devices"
        return try {
            val uid = requireUserId()
            require(consentGranted) { "Explicit informed consent is required before registering a device." }
            val cleanName = deviceName.trim().take(100)
            require(cleanName.length >= 2) { "Device name must be at least 2 characters." }

            val docRef = db.collection("devices").document()
            docPath = docRef.path
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "deviceName" to cleanName,
                "platform" to platform.name,
                "osVersion" to osVersion.trim().ifBlank { "Unknown" }.take(60),
                "model" to model.trim().ifBlank { "Unknown" }.take(100),
                "connectionStatus" to ConnectionStatus.ONLINE.name,
                "consentGranted" to true,
                "consentText" to consentText.take(500),
                "lastHeartbeat" to FieldValue.serverTimestamp(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            clientId?.takeIf { it.isNotBlank() }?.let { payload["clientId"] = it.take(128) }
            notes?.trim()?.takeIf { it.isNotEmpty() }?.let { payload["notes"] = it.take(1000) }
            docRef.set(payload).await()
            logAuditInternal("DEVICE_REGISTERED", "device", docRef.id, "Consent-based device registered: $cleanName")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateDeviceConnection(device: MonitoredDevice, status: ConnectionStatus): Result<Unit> {
        val docPath = "devices/${device.id}"
        return try {
            requireUserId()
            db.collection("devices").document(device.id).update(
                mapOf(
                    "connectionStatus" to status.name,
                    "lastHeartbeat" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            logAuditInternal("DEVICE_STATUS_UPDATED", "device", device.id, "${device.deviceName} -> ${status.name}")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteDevice(deviceId: String): Result<Unit> {
        val docPath = "devices/$deviceId"
        return try {
            requireUserId()
            db.collection("devices").document(deviceId).delete().await()
            logAuditInternal("DEVICE_REMOVED", "device", deviceId, "Removed consent-monitored device")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- SECURITY ANALYSES (MOBILE, MALWARE, NETWORK, WEB/API) ---

    fun observeAnalyses(uid: String, isAdmin: Boolean): Flow<List<SecurityAnalysisRecord>> {
        val query = if (isAdmin) {
            db.collection("security_analyses")
        } else {
            db.collection("security_analyses").whereEqualTo("userId", uid)
        }
        return query.observeList("security_analyses", uid) { it.createdAt }
    }

    suspend fun saveAnalysis(
        labType: LabType,
        targetName: String,
        riskLevel: RiskLevel,
        sha256: String?,
        md5: String?,
        summary: String,
        findings: List<String>,
        details: String?,
        authorizedConfirmed: Boolean
    ): Result<Unit> {
        var docPath = "security_analyses"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("security_analyses").document()
            docPath = docRef.path
            val safeFindings = findings.take(40).map { it.take(300) }
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "labType" to labType.name,
                "targetName" to targetName.trim().ifBlank { "Unnamed Target" }.take(200),
                "riskLevel" to riskLevel.name,
                "summary" to summary.trim().ifBlank { "Completed" }.take(1500),
                "findings" to safeFindings,
                "authorizedConfirmed" to authorizedConfirmed,
                "createdAt" to FieldValue.serverTimestamp()
            )
            sha256?.takeIf { it.isNotBlank() }?.let { payload["sha256"] = it.take(128) }
            md5?.takeIf { it.isNotBlank() }?.let { payload["md5"] = it.take(64) }
            details?.takeIf { it.isNotBlank() }?.let { payload["details"] = it.take(8000) }

            docRef.set(payload).await()

            if (riskLevel == RiskLevel.HIGH || riskLevel == RiskLevel.CRITICAL) {
                createSecurityAlertInternal(
                    targetUid = uid,
                    severity = riskLevel,
                    category = labType.name,
                    title = "${riskLevel.name} Risk Detected: ${targetName.take(60)}",
                    message = summary.take(300)
                )
            }
            logAuditInternal("ANALYSIS_SAVED", "security_analysis", docRef.id, "${labType.name}: ${targetName.take(80)} [${riskLevel.name}]")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    // --- DIGITAL FORENSICS LAB ---

    fun observeForensicCases(uid: String, isAdmin: Boolean): Flow<List<ForensicCase>> {
        val query = if (isAdmin) {
            db.collection("forensic_cases")
        } else {
            db.collection("forensic_cases").whereEqualTo("userId", uid)
        }
        return query.observeList("forensic_cases", uid) { it.updatedAt ?: it.createdAt }
    }

    fun observeForensicEvidence(uid: String, isAdmin: Boolean): Flow<List<ForensicEvidence>> {
        val query = if (isAdmin) {
            db.collection("forensic_evidence")
        } else {
            db.collection("forensic_evidence").whereEqualTo("userId", uid)
        }
        return query.observeList("forensic_evidence", uid) { it.collectedAt }
    }

    suspend fun createForensicCase(
        caseNumber: String,
        title: String,
        leadInvestigator: String,
        notes: String?
    ): Result<Unit> {
        var docPath = "forensic_cases"
        return try {
            val uid = requireUserId()
            val cleanNumber = caseNumber.trim().take(50)
            val cleanTitle = title.trim().take(150)
            val cleanLead = leadInvestigator.trim().take(100)
            require(cleanNumber.length >= 2 && cleanTitle.length >= 2 && cleanLead.length >= 2) {
                "Case number, title, and lead investigator must be at least 2 characters."
            }
            val docRef = db.collection("forensic_cases").document()
            docPath = docRef.path
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "caseNumber" to cleanNumber,
                "title" to cleanTitle,
                "leadInvestigator" to cleanLead,
                "status" to CaseStatus.OPEN.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            notes?.trim()?.takeIf { it.isNotEmpty() }?.let { payload["notes"] = it.take(4000) }
            docRef.set(payload).await()
            logAuditInternal("FORENSIC_CASE_CREATED", "forensic_case", docRef.id, "Case $cleanNumber: $cleanTitle")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateForensicCaseStatus(caseItem: ForensicCase, status: CaseStatus, notes: String?): Result<Unit> {
        val docPath = "forensic_cases/${caseItem.id}"
        return try {
            requireUserId()
            val updateMap = mutableMapOf<String, Any>(
                "status" to status.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (notes != null) {
                updateMap["notes"] = notes.take(4000)
            }
            db.collection("forensic_cases").document(caseItem.id).update(updateMap).await()
            logAuditInternal("FORENSIC_CASE_UPDATED", "forensic_case", caseItem.id, "Case ${caseItem.caseNumber} -> ${status.name}")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun addForensicEvidence(
        caseId: String,
        fileName: String,
        mimeType: String,
        fileSizeBytes: Long,
        sha256Hash: String,
        md5Hash: String,
        custodyNotes: String?
    ): Result<Unit> {
        var docPath = "forensic_evidence"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("forensic_evidence").document()
            docPath = docRef.path
            val payload = mutableMapOf<String, Any>(
                "userId" to uid,
                "caseId" to caseId,
                "fileName" to fileName.trim().ifBlank { "evidence.bin" }.take(200),
                "mimeType" to mimeType.trim().ifBlank { "application/octet-stream" }.take(120),
                "fileSizeBytes" to fileSizeBytes.coerceAtLeast(0L),
                "sha256Hash" to sha256Hash,
                "md5Hash" to md5Hash,
                "integrityStatus" to IntegrityStatus.VERIFIED.name,
                "lastVerifiedAt" to FieldValue.serverTimestamp(),
                "collectedAt" to FieldValue.serverTimestamp()
            )
            custodyNotes?.trim()?.takeIf { it.isNotEmpty() }?.let { payload["custodyNotes"] = it.take(2000) }
            docRef.set(payload).await()
            logAuditInternal("EVIDENCE_COLLECTED", "forensic_evidence", docRef.id, "Added $fileName to case $caseId")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun verifyForensicEvidence(evidence: ForensicEvidence, matchesOriginal: Boolean, note: String): Result<Unit> {
        val docPath = "forensic_evidence/${evidence.id}"
        return try {
            requireUserId()
            val nextStatus = if (matchesOriginal) IntegrityStatus.VERIFIED.name else IntegrityStatus.MISMATCH.name
            db.collection("forensic_evidence").document(evidence.id).update(
                mapOf(
                    "integrityStatus" to nextStatus,
                    "custodyNotes" to note.take(2000),
                    "lastVerifiedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            logAuditInternal("EVIDENCE_VERIFIED", "forensic_evidence", evidence.id, "${evidence.fileName} -> $nextStatus")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- KERRY AI MESSAGES & ADMIN KERRY CENTER ---

    fun observeKerryMessages(uid: String, isAdmin: Boolean): Flow<List<KerryMessageRecord>> {
        val query = if (isAdmin) {
            db.collection("kerry_messages")
        } else {
            db.collection("kerry_messages").whereEqualTo("userId", uid)
        }
        return query.observeList("kerry_messages", uid) { it.createdAt }
    }

    suspend fun saveKerryMessage(
        profile: UserProfile,
        conversationId: String,
        prompt: String,
        response: String,
        languageCode: String
    ): Result<Unit> {
        var docPath = "kerry_messages"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("kerry_messages").document()
            docPath = docRef.path
            val safeLang = if (languageCode in listOf("ht", "fr", "en", "auto")) languageCode else "auto"
            val payload = mapOf(
                "userId" to uid,
                "userFullName" to profile.fullName.ifBlank { "Operator" }.take(100),
                "username" to profile.username.ifBlank { "operator" }.take(40),
                "userEmail" to profile.email.ifBlank { requireUserEmail() }.take(150),
                "userPhone" to profile.phone.ifBlank { "N/A" }.take(30),
                "conversationId" to conversationId.take(128),
                "prompt" to prompt.take(4000),
                "response" to response.take(16000),
                "languageCode" to safeLang,
                "reviewStatus" to KerryReviewStatus.UNREAD.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun reviewKerryMessage(messageId: String, status: KerryReviewStatus): Result<Unit> {
        val docPath = "kerry_messages/$messageId"
        return try {
            val adminUid = requireUserId()
            db.collection("kerry_messages").document(messageId).update(
                mapOf(
                    "reviewStatus" to status.name,
                    "reviewedByAdmin" to adminUid,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            logAuditInternal("KERRY_MESSAGE_REVIEWED", "kerry_message", messageId, "Marked ${status.name}")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- SECURITY ALERTS & AUDIT LOGS ---

    fun observeSecurityAlerts(uid: String, isAdmin: Boolean): Flow<List<SecurityAlert>> {
        val query = if (isAdmin) {
            db.collection("security_alerts")
        } else {
            db.collection("security_alerts").whereEqualTo("userId", uid)
        }
        return query.observeList("security_alerts", uid) { it.createdAt }
    }

    suspend fun acknowledgeAlert(alertId: String): Result<Unit> {
        val docPath = "security_alerts/$alertId"
        return try {
            requireUserId()
            db.collection("security_alerts").document(alertId).update(
                mapOf("acknowledged" to true)
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    fun observeAuditLogs(uid: String, isAdmin: Boolean): Flow<List<AuditLog>> {
        val query = if (isAdmin) {
            db.collection("audit_logs")
        } else {
            db.collection("audit_logs").whereEqualTo("actorUid", uid)
        }
        return query.observeList("audit_logs", uid) { it.createdAt }
    }

    private suspend fun createSecurityAlertInternal(
        targetUid: String,
        severity: RiskLevel,
        category: String,
        title: String,
        message: String
    ) {
        val docRef = db.collection("security_alerts").document()
        docRef.set(
            mapOf(
                "userId" to targetUid,
                "severity" to severity.name,
                "category" to category.take(60),
                "title" to title.take(140),
                "message" to message.take(1000),
                "acknowledged" to false,
                "createdAt" to FieldValue.serverTimestamp()
            )
        ).await()
    }

    private suspend fun logAuditInternal(
        action: String,
        targetType: String,
        targetId: String,
        details: String
    ) {
        val uid = auth.currentUser?.uid ?: return
        val email = auth.currentUser?.email ?: "unknown@gedk.cyber"
        val docRef = db.collection("audit_logs").document()
        docRef.set(
            mapOf(
                "actorUid" to uid,
                "actorEmail" to email.take(150),
                "action" to action.take(80),
                "targetType" to targetType.take(60),
                "targetId" to targetId.take(128),
                "details" to details.take(1000),
                "createdAt" to FieldValue.serverTimestamp()
            )
        ).await()
    }
}
