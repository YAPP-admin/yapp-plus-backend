package backend.yappplus.lambda

import backend.yappplus.YappplusApplication
import backend.yappplus.attendance.application.TeamAttendancePhotoService
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.InputStream
import java.io.OutputStream

/** Invoked only by the scheduled retention job; no HTTP request is routed here. */
class TeamPhotoCleanupLambdaHandler internal constructor(private val service: TeamAttendancePhotoService,
    private val settlementPhotos: backend.yappplus.afterparty.application.SettlementPhotoService? = null) : RequestStreamHandler {
    constructor() : this(defaultContext.getBean(TeamAttendancePhotoService::class.java),defaultContext.getBean(backend.yappplus.afterparty.application.SettlementPhotoService::class.java))

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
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
        output.write("{\"deletedCount\":$deleted,\"overdueCount\":$overdue}".toByteArray())
    }

    private companion object {
        val nextSettlementFirst = java.util.concurrent.atomic.AtomicBoolean(true)
        val defaultContext by lazy { SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run() }
    }
}
