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
class TeamPhotoCleanupLambdaHandler internal constructor(private val service: TeamAttendancePhotoService) : RequestStreamHandler {
    constructor() : this(defaultService)

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        var deleted = 0
        while (true) {
            val count = service.cleanup(100)
            deleted += count
            if (count < 100) break
        }
        val overdue = service.overdueCleanupCount()
        println("""{"_aws":{"Timestamp":${System.currentTimeMillis()},"CloudWatchMetrics":[{"Namespace":"Yappplus/Attendance","Dimensions":[["Environment"]],"Metrics":[{"Name":"TeamPhotoCleanupOverdue","Unit":"Count"}]}]},"Environment":"${System.getenv("ENVIRONMENT") ?: "unknown"}","TeamPhotoCleanupOverdue":$overdue,"DeletedCount":$deleted}""")
        output.write("{\"deletedCount\":$deleted,\"overdueCount\":$overdue}".toByteArray())
    }

    private companion object {
        val defaultService: TeamAttendancePhotoService by lazy {
            SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run()
                .getBean(TeamAttendancePhotoService::class.java)
        }
    }
}
