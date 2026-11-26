package backend.yappplus.attendance.application

import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.staff.StaffId
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import java.time.Duration
import java.time.Instant
import java.util.UUID

class TeamPhotoInvalidException(message: String) : AttendanceApplicationException(message)
class TeamPhotoUnavailableException(message: String) : AttendanceApplicationException(message)
class TeamPhotoNotEligibleException : AttendanceApplicationException("Current team player membership is required.")
class TeamPhotoNotFoundException : AttendanceApplicationException("Team attendance photo was not found.")
class TeamPhotoPendingException : AttendanceApplicationException("아직 판단되지 않은 팀 출석 정보가 남아 있다")
class TeamPhotoStorageException(cause: Throwable? = null) : AttendanceApplicationException("Team attendance photo storage failed.", cause)

data class TeamPhotoPresignCommand(val sessionId: Long, val userId: UserId, val filename: String, val contentType: String, val sizeBytes: Long, val checksumSha256: String)
data class TeamPhotoUploadUrl(val imageKey: String, val uploadUrl: String, val signedHeaders: Map<String, String>, val expiresAt: Instant)
data class TeamPhotoSubmitCommand(val sessionId: Long, val userId: UserId, val imageKey: String, val selectedMembershipIds: Set<Long>)
data class TeamPhotoSubmitted(val photoId: Long, val submittedAt: Instant, val status: String)
data class TeamPhotoDecisionCommand(val generationId: GenerationId, val sessionId: Long, val photoId: Long, val decision: TeamPhotoDecision, val reason: String?, val actor: StaffId)
enum class TeamPhotoDecision { APPROVED, REJECTED }
data class TeamPhotoDecided(val photoId: Long, val status: String, val decidedAt: Instant)
data class TeamPhotoMemberView(val membershipId: Long, val userName: String?, val selected: Boolean, val provisionalStatus: String, val priorReports: List<TeamPhotoReportView>)
data class TeamPhotoReportView(
    val type: String,
    val reported: Boolean,
    val reason: String?,
    val submittedAt: Instant? = null,
)
data class TeamPhotoView(val photoId: Long, val teamId: Long, val teamName: String, val uploaderId: Long, val uploaderName: String?, val submittedAt: Instant, val uploadedAt: Instant, val imageKey: String, val objectVersionId: String, val status: String, val members: List<TeamPhotoMemberView>)
data class TeamPhotoWithUrl(val photoId: Long, val teamId: Long, val teamName: String, val uploaderId: Long, val uploaderName: String?, val submittedAt: Instant, val status: String, val readUrl: String?, val members: List<TeamPhotoMemberView>)
data class TeamPhotoInspect(val contentType: String, val sizeBytes: Long, val checksumSha256: String, val objectVersionId: String, val uploadedAt: Instant)
data class TeamPhotoUploadReservation(val sessionId: Long, val userId: UserId, val imageKey: String, val contentType: String, val sizeBytes: Long, val checksumSha256: String)
data class TeamPhotoCleanupCandidate(val imageKey: String, val uploadedAt: Instant?)

interface TeamPhotoPort {
    fun reserve(command: TeamPhotoPresignCommand, imageKey: String, expiresAt: Instant)
    fun uploadFor(command: TeamPhotoSubmitCommand): TeamPhotoUploadReservation
    fun submit(command: TeamPhotoSubmitCommand, inspected: TeamPhotoInspect): TeamPhotoSubmitted
    fun list(generationId: GenerationId, sessionId: Long): List<TeamPhotoView>
    fun decide(command: TeamPhotoDecisionCommand): TeamPhotoDecided
    fun cleanupCandidates(now: Instant, limit: Int): List<TeamPhotoCleanupCandidate>
    fun markDeleted(imageKey: String)
    fun countOverdue(now: Instant): Long
}

interface TeamPhotoStoragePort {
    fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl
    fun inspect(imageKey: String): TeamPhotoInspect
    fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray
    fun presignGet(imageKey: String, versionId: String, ttl: Duration): String
    fun deleteAllVersions(imageKey: String)
}

class TeamAttendancePhotoService(
    private val port: TeamPhotoPort,
    private val storage: TeamPhotoStoragePort,
    private val transactionRunner: TransactionRunner,
    private val clock: java.time.Clock,
) {
    fun presign(command: TeamPhotoPresignCommand): TeamPhotoUploadUrl {
        validateMetadata(command)
        val imageKey = "attendance/team/${UUID.randomUUID()}"
        val expiresAt = clock.instant().plus(Duration.ofMinutes(5))
        return transactionRunner.required {
            port.reserve(command, imageKey, expiresAt)
            storage.presignPut(imageKey, command.contentType, command.checksumSha256, Duration.ofMinutes(5))
        }
    }

    fun submit(command: TeamPhotoSubmitCommand): TeamPhotoSubmitted {
        if (command.selectedMembershipIds.isEmpty()) throw TeamPhotoInvalidException("Select at least one team member.")
        val expected = port.uploadFor(command)
        val inspected = storage.inspect(command.imageKey)
        if (inspected.contentType != expected.contentType || inspected.sizeBytes != expected.sizeBytes || inspected.checksumSha256 != expected.checksumSha256) {
            throw TeamPhotoInvalidException("Uploaded image does not match the reserved metadata.")
        }
        val prefix = storage.readPrefix(command.imageKey, inspected.objectVersionId, 8)
        if (!validMagic(inspected.contentType, prefix)) throw TeamPhotoInvalidException("Uploaded image is not JPEG or PNG.")
        return transactionRunner.required { port.submit(command, inspected) }
    }

    fun list(generationId: GenerationId, sessionId: Long): List<TeamPhotoWithUrl> = port.list(generationId, sessionId).map { photo ->
        val expiresAt = photo.uploadedAt.atZone(java.time.ZoneOffset.UTC).plusMonths(6).toInstant()
        val remaining = Duration.between(clock.instant(), expiresAt)
        val readUrl = if (remaining > Duration.ZERO) storage.presignGet(photo.imageKey, photo.objectVersionId, minOf(remaining, Duration.ofMinutes(5))) else null
        TeamPhotoWithUrl(photo.photoId, photo.teamId, photo.teamName, photo.uploaderId, photo.uploaderName, photo.submittedAt, photo.status, readUrl, photo.members)
    }

    fun decide(command: TeamPhotoDecisionCommand): TeamPhotoDecided {
        if (command.reason != null && command.reason.length > 500) throw TeamPhotoInvalidException("Decision reason is too long.")
        return transactionRunner.required { port.decide(command) }
    }

    fun cleanup(limit: Int = 100): Int {
        val now = clock.instant()
        val candidates = port.cleanupCandidates(now, limit)
        candidates.forEach { candidate ->
            storage.deleteAllVersions(candidate.imageKey)
            port.markDeleted(candidate.imageKey)
        }
        return candidates.size
    }

    fun overdueCleanupCount(): Long = port.countOverdue(clock.instant())

    private fun validateMetadata(command: TeamPhotoPresignCommand) {
        if (command.contentType !in setOf("image/jpeg", "image/png") || command.sizeBytes !in 1..10_485_760) {
            throw TeamPhotoInvalidException("Only JPEG/PNG images up to 10 MB are allowed.")
        }
        if (command.filename.isBlank() || runCatching { java.util.Base64.getDecoder().decode(command.checksumSha256).size }.getOrNull() != 32) {
            throw TeamPhotoInvalidException("Image metadata is required.")
        }
    }

    private fun validMagic(contentType: String, bytes: ByteArray): Boolean = when (contentType) {
        "image/jpeg" -> bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        "image/png" -> bytes.size >= 8 && bytes.take(8) == listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).map(Int::toByte)
        else -> false
    }
}
