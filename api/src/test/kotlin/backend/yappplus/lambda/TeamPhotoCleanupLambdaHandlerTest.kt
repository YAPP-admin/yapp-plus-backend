package backend.yappplus.lambda

import backend.yappplus.attendance.application.*
import backend.yappplus.attendance.application.port.TransactionRunner
import backend.yappplus.user.GenerationId
import com.amazonaws.services.lambda.runtime.Context
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.mockito.Mockito.mock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

internal class TeamPhotoCleanupLambdaHandlerTest : FunSpec({
    test("예약 만료 객체의 모든 S3 버전을 삭제하고 기한 초과 지표를 반환한다") {
        val port = CleanupPort()
        val storage = CleanupStorage()
        val service = TeamAttendancePhotoService(port, storage,
            object : TransactionRunner { override fun <T : Any> required(block: () -> T): T = block() },
            Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC))
        val output = ByteArrayOutputStream()
        TeamPhotoCleanupLambdaHandler(service).handleRequest(ByteArrayInputStream(byteArrayOf()), output, mock(Context::class.java))
        output.toString(Charsets.UTF_8) shouldBe "{\"deletedCount\":1,\"overdueCount\":2}"
        storage.deleted shouldBe listOf("attendance/team/expired")
        port.marked shouldBe listOf("attendance/team/expired")
    }
})

private class CleanupPort : TeamPhotoPort {
    var calls = 0
    val marked = mutableListOf<String>()
    override fun reserve(command: TeamPhotoPresignCommand, imageKey: String, expiresAt: Instant) = error("unused")
    override fun uploadFor(command: TeamPhotoSubmitCommand): TeamPhotoUploadReservation = error("unused")
    override fun submit(command: TeamPhotoSubmitCommand, inspected: TeamPhotoInspect): TeamPhotoSubmitted = error("unused")
    override fun list(generationId: GenerationId, sessionId: Long): List<TeamPhotoView> = error("unused")
    override fun decide(command: TeamPhotoDecisionCommand): TeamPhotoDecided = error("unused")
    override fun cleanupCandidates(now: Instant, limit: Int): List<TeamPhotoCleanupCandidate> =
        if (calls++ == 0) listOf(TeamPhotoCleanupCandidate("attendance/team/expired", null)) else emptyList()
    override fun markDeleted(imageKey: String) { marked += imageKey }
    override fun countOverdue(now: Instant): Long = 2
}

private class CleanupStorage : TeamPhotoStoragePort {
    val deleted = mutableListOf<String>()
    override fun presignPut(imageKey: String, contentType: String, checksumSha256: String, ttl: Duration): TeamPhotoUploadUrl = error("unused")
    override fun inspect(imageKey: String): TeamPhotoInspect = error("unused")
    override fun readPrefix(imageKey: String, versionId: String, maximumBytes: Int): ByteArray = error("unused")
    override fun presignGet(imageKey: String, versionId: String, ttl: Duration): String = error("unused")
    override fun deleteAllVersions(imageKey: String) { deleted += imageKey }
}
