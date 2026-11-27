package backend.yappplus.lambda

import backend.yappplus.YappplusApplication
import backend.yappplus.attendance.application.AttendanceAutoCloseResult
import backend.yappplus.attendance.application.AttendanceAutoCloseService
import backend.yappplus.attendance.application.TeamAttendancePhotoService
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import tools.jackson.databind.json.JsonMapper

/** Invoked by the private attendance and retention scheduler; no HTTP request is routed here. */
class TeamPhotoCleanupLambdaHandler internal constructor(
    private val service: TeamAttendancePhotoService,
    private val settlementPhotos: backend.yappplus.afterparty.application.SettlementPhotoService? = null,
    private val autoClose: AttendanceAutoCloseService? = null,
) : RequestStreamHandler {
    constructor() : this(
        defaultContext.getBean(TeamAttendancePhotoService::class.java),
        defaultContext.getBean(backend.yappplus.afterparty.application.SettlementPhotoService::class.java),
        defaultContext.getBean(AttendanceAutoCloseService::class.java),
    )

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        val raw = input.bufferedReader().readText()
        val scheduledAt = raw.takeIf { it.isNotBlank() }?.let {
            payloadMapper.readTree(it)["scheduledAt"]?.takeIf { value -> value.isString }?.stringValue()?.let(Instant::parse)
        }
        var closeResult = AttendanceAutoCloseResult(0, 0)
        var closeFailure: Exception? = null
        val retainThisInvocation = scheduledAt == null || scheduledAt.atOffset(ZoneOffset.UTC).minute == 0
        val closeBudget = if (retainThisInvocation) 120_000 else 60_000
        if (scheduledAt != null && autoClose != null && context.remainingTimeInMillis >= closeBudget) {
            try {
                closeResult = autoClose.closeDue(100) { context.remainingTimeInMillis >= closeBudget }
            } catch (exception: Exception) {
                closeFailure = exception
            }
            println("""{"ClosedSessionCount":${closeResult.closedCount},"AttendanceCloseFailures":${closeResult.failedCount + if (closeFailure == null) 0 else 1}}""")
        }
        // Retention keeps its hourly cadence; legacy/manual invocations without a schedule run retention.
        if (!retainThisInvocation) {
            closeFailure?.let { throw it }
            check(closeResult.failedCount == 0) { "Automatic attendance close failed for ${closeResult.failedCount} sessions." }
            output.write("""{"closedSessionCount":${closeResult.closedCount}}""".toByteArray())
            return
        }
        var deleted = 0
        // Alternate small pages; one source's backlog must not drain the entire invocation.
        val settlementFirst = nextSettlementFirst.getAndSet(!nextSettlementFirst.get())
        val exhausted = booleanArrayOf(false,settlementPhotos==null)
        while(!exhausted.all { it }) {
            for(index in if(settlementFirst) listOf(1,0) else listOf(0,1)) {
                if(exhausted[index]) continue
                if(context.remainingTimeInMillis<=60_000) break
                val count=if(index==0)service.cleanup(10)else requireNotNull(settlementPhotos).cleanup(10)
                deleted+=count
                exhausted[index]=count<10
            }
            if(context.remainingTimeInMillis<=60_000) break
        }
        val overdue = service.overdueCleanupCount()
        println("""{"_aws":{"Timestamp":${System.currentTimeMillis()},"CloudWatchMetrics":[{"Namespace":"Yappplus/Attendance","Dimensions":[["Environment"]],"Metrics":[{"Name":"TeamPhotoCleanupOverdue","Unit":"Count"}]}]},"Environment":"${System.getenv("ENVIRONMENT") ?: "unknown"}","TeamPhotoCleanupOverdue":$overdue,"DeletedCount":$deleted}""")
        closeFailure?.let { throw it }
        check(closeResult.failedCount == 0) { "Automatic attendance close failed for ${closeResult.failedCount} sessions." }
        output.write("{\"deletedCount\":$deleted,\"overdueCount\":$overdue}".toByteArray())
    }

    private companion object {
        val payloadMapper = JsonMapper.builder().build()
        val nextSettlementFirst = java.util.concurrent.atomic.AtomicBoolean(true)
        val defaultContext by lazy { SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run() }
    }
}
