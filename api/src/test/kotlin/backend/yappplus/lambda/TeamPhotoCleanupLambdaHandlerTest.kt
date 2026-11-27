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
    test("분 단위 예약은 사진 삭제 없이 FCM과 별도로 출석을 마감한다") {
        val teams = mock(TeamAttendancePhotoService::class.java)
        val port = mock(AttendanceAutoClosePort::class.java)
        val target = DueAttendanceClose(GenerationId(1), 2)
        org.mockito.Mockito.`when`(port.findDueAttendanceCloses(100)).thenReturn(listOf(target))
        org.mockito.Mockito.`when`(port.closeIfDue(target)).thenReturn(true)
        val input = ByteArrayInputStream("""{"scheduledAt":"2026-10-26T00:13:00Z"}""".toByteArray())
        val output = ByteArrayOutputStream()
        TeamPhotoCleanupLambdaHandler(teams, autoClose = AttendanceAutoCloseService(port))
            .handleRequest(input, output, budgetContext())
        output.toString(Charsets.UTF_8) shouldBe """{"closedSessionCount":1}"""
        org.mockito.Mockito.verifyNoInteractions(teams)
    }

    test("시간 시작 예약은 출석 마감과 사진 삭제를 함께 수행한다") {
        val teams = mock(TeamAttendancePhotoService::class.java)
        val port = mock(AttendanceAutoClosePort::class.java)
        org.mockito.Mockito.`when`(port.findDueAttendanceCloses(100)).thenReturn(emptyList())
        TeamPhotoCleanupLambdaHandler(teams, autoClose = AttendanceAutoCloseService(port))
            .handleRequest(ByteArrayInputStream("""{"scheduledAt":"2026-10-26T01:00:00Z"}""".toByteArray()),
                ByteArrayOutputStream(), budgetContext())
        org.mockito.Mockito.verify(teams).cleanup(10)
        org.mockito.Mockito.verify(port).findDueAttendanceCloses(100)
    }

    test("예약 만료 객체의 모든 S3 버전을 삭제하고 기한 초과 지표를 반환한다") {
        val port = CleanupPort()
        val storage = CleanupStorage()
        val service = TeamAttendancePhotoService(port, storage,
            object : TransactionRunner { override fun <T : Any> required(block: () -> T): T = block() },
            Clock.fixed(Instant.parse("2026-10-26T00:00:00Z"), ZoneOffset.UTC))
        val output = ByteArrayOutputStream()
        TeamPhotoCleanupLambdaHandler(service).handleRequest(ByteArrayInputStream(byteArrayOf()), output, budgetContext())
        output.toString(Charsets.UTF_8) shouldBe "{\"deletedCount\":1,\"overdueCount\":2}"
        storage.deleted shouldBe listOf("attendance/team/expired")
        port.marked shouldBe listOf("attendance/team/expired")
    }
    test("기존팀사진과정산사진의정리를한번의예약호출에서수행한다") {
        val service=TeamAttendancePhotoService(CleanupPort(),CleanupStorage(),object:TransactionRunner{override fun<T:Any>required(block:()->T):T=block()},Clock.systemUTC())
        val settlements=mock(backend.yappplus.afterparty.application.SettlementPhotoService::class.java)
        org.mockito.Mockito.`when`(settlements.cleanup(10)).thenReturn(3)
        val output=ByteArrayOutputStream()
        TeamPhotoCleanupLambdaHandler(service,settlements).handleRequest(ByteArrayInputStream(byteArrayOf()),output,budgetContext())
        output.toString(Charsets.UTF_8) shouldBe "{\"deletedCount\":4,\"overdueCount\":2}"
        org.mockito.Mockito.verify(settlements).cleanup(10)
    }

    test("남은시간이60초이하이면새삭제를시작하지않는다") {
        val teams=mock(TeamAttendancePhotoService::class.java)
        val settlements=mock(backend.yappplus.afterparty.application.SettlementPhotoService::class.java)
        TeamPhotoCleanupLambdaHandler(teams,settlements).handleRequest(ByteArrayInputStream(byteArrayOf()),ByteArrayOutputStream(),budgetContext(60_000))
        org.mockito.Mockito.verify(teams,org.mockito.Mockito.never()).cleanup(org.mockito.ArgumentMatchers.anyInt())
        org.mockito.Mockito.verify(settlements,org.mockito.Mockito.never()).cleanup(org.mockito.ArgumentMatchers.anyInt())
    }
    test("팀사진적체가있어도작은페이지를교대로처리해정산사진이먼저진행기회를얻는다") {
        val teams=mock(TeamAttendancePhotoService::class.java)
        val settlements=mock(backend.yappplus.afterparty.application.SettlementPhotoService::class.java)
        org.mockito.Mockito.`when`(teams.cleanup(10)).thenReturn(10,10,0)
        org.mockito.Mockito.`when`(settlements.cleanup(10)).thenReturn(2)
        TeamPhotoCleanupLambdaHandler(teams,settlements).handleRequest(ByteArrayInputStream(byteArrayOf()),ByteArrayOutputStream(),budgetContext())
        org.mockito.Mockito.verify(teams,org.mockito.Mockito.times(3)).cleanup(10)
        org.mockito.Mockito.verify(settlements).cleanup(10)
    }
    test("페이지처리도중시간이부족해지면후속삭제페이지를중단한다") {
        val teams=mock(TeamAttendancePhotoService::class.java)
        val settlements=mock(backend.yappplus.afterparty.application.SettlementPhotoService::class.java)
        val remaining=java.util.concurrent.atomic.AtomicInteger(120_000)
        org.mockito.Mockito.`when`(teams.cleanup(10)).thenAnswer{remaining.set(59_000);10}
        org.mockito.Mockito.`when`(settlements.cleanup(10)).thenAnswer{remaining.set(59_000);10}
        val ctx=mock(Context::class.java);org.mockito.Mockito.`when`(ctx.remainingTimeInMillis).thenAnswer{remaining.get()}
        TeamPhotoCleanupLambdaHandler(teams,settlements).handleRequest(ByteArrayInputStream(byteArrayOf()),ByteArrayOutputStream(),ctx)
        val calls=org.mockito.Mockito.mockingDetails(teams).invocations.count{it.method.name=="cleanup"}+org.mockito.Mockito.mockingDetails(settlements).invocations.count{it.method.name=="cleanup"}
        calls shouldBe 1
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

private fun budgetContext(millis:Int=120_000):Context=mock(Context::class.java).also { org.mockito.Mockito.`when`(it.remainingTimeInMillis).thenReturn(millis) }
