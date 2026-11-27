package backend.yappplus.attendance.application

import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.user.GenerationId
import backend.yappplus.user.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

internal class TeamAttendancePhotoServiceTest : FunSpec({
    val now = Instant.parse("2026-10-26T00:00:00Z")
    val clock = Clock.fixed(now, ZoneOffset.UTC)
    val transaction = object : TransactionRunner { override fun <T : Any> required(block: () -> T): T = block() }

    test("사진이 업로드 후 정확히 6개월이 되면 열람 URL을 발급하지 않는다") {
        val uploaded = Instant.parse("2026-04-26T00:00:00Z")
        val storage = RecordingStorage()
        val service = TeamAttendancePhotoService(StubPhotoPort(photo(uploaded)), storage, transaction, clock)
        service.list(GenerationId(1), 2).single().readUrl shouldBe null
        storage.lastGetVersion shouldBe null
    }

    test("만료 직전 사진은 남은 시간만큼만 버전 고정 URL을 발급한다") {
        val uploaded = Instant.parse("2026-04-26T00:01:00Z")
        val storage = RecordingStorage()
        val service = TeamAttendancePhotoService(StubPhotoPort(photo(uploaded)), storage, transaction, clock)
        service.list(GenerationId(1), 2).single().readUrl shouldBe "private-url"
        storage.lastGetVersion shouldBe "version-1"
        storage.lastGetTtl shouldBe Duration.ofMinutes(1)
    }

    test("업로드 URL은 팀원 자격 예약이 성공한 뒤에만 발급한다") {
        val storage = RecordingStorage()
        val port = StubPhotoPort(photo(now)).apply { reserveFailure = true }
        val service = TeamAttendancePhotoService(port, storage, transaction, clock)
        (runCatching { service.presign(TeamPhotoPresignCommand(2, UserId(3), "team.png", "image/png", 100, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")) }
            .exceptionOrNull() is TeamPhotoNotEligibleException) shouldBe true
        storage.putCalled shouldBe false
    }

    test("새 업로드·열람 URL은 최대 5분 동안만 유효하다") {
        val storage = RecordingStorage()
        val port = StubPhotoPort(photo(now))
        val service = TeamAttendancePhotoService(port, storage, transaction, clock)
        service.presign(TeamPhotoPresignCommand(2, UserId(3), "team.png", "image/png", 100, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="))
        port.reservedExpiresAt shouldBe now.plus(Duration.ofMinutes(5))
        storage.lastPutTtl shouldBe Duration.ofMinutes(5)
        service.list(GenerationId(1), 2).single().readUrl shouldBe "private-url"
        storage.lastGetTtl shouldBe Duration.ofMinutes(5)
    }
})

private fun photo(uploadedAt: Instant) = TeamPhotoView(1, 1, "팀", 3, "제출자", uploadedAt, uploadedAt,
    "attendance/team/one", "version-1", "PENDING", emptyList())

private class StubPhotoPort(private val view: TeamPhotoView) : TeamPhotoPort {
    var reserveFailure = false
    var reservedExpiresAt: Instant? = null
    override fun reserve(command: TeamPhotoPresignCommand, imageKey: String, expiresAt: Instant) {
        if (reserveFailure) throw TeamPhotoNotEligibleException()
        reservedExpiresAt = expiresAt
    }
    override fun uploadFor(command: TeamPhotoSubmitCommand): TeamPhotoUploadReservation = error("unused")
    override fun submit(command: TeamPhotoSubmitCommand, inspected: TeamPhotoInspect): TeamPhotoSubmitted = error("unused")
    override fun list(generationId: GenerationId, sessionId: Long): List<TeamPhotoView> = listOf(view)
    override fun decide(command: TeamPhotoDecisionCommand): TeamPhotoDecided = error("unused")
    override fun cleanupCandidates(now: Instant, limit: Int): List<TeamPhotoCleanupCandidate> = emptyList()
    override fun markDeleted(imageKey: String) = Unit
    override fun countOverdue(now: Instant): Long = 0
}

private class RecordingStorage : TeamPhotoStoragePort {
    var putCalled = false
    var lastPutTtl: Duration? = null
    var lastGetVersion: String? = null
    var lastGetTtl: Duration? = null
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl {
        putCalled = true
        lastPutTtl = ttl
        return TeamPhotoUploadUrl(imageKey, "put-url", emptyMap(), Instant.now().plus(ttl))
    }
    override fun inspect(imageKey: String): TeamPhotoInspect = error("unused")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("unused")
    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String {
        lastGetVersion = versionId
        lastGetTtl = ttl
        return "private-url"
    }
    override fun deleteAllVersions(imageKey: String) = Unit
}
