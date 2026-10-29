package backend.yappplus.notification

import backend.yappplus.YappplusApplication
import backend.yappplus.notification.application.NotificationService
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.InputStream
import java.io.OutputStream

/** The scheduled worker has no public HTTP route. */
class NotificationDispatchLambdaHandler internal constructor(
    private val service: NotificationService,
    private val enabled: Boolean,
) : RequestStreamHandler {
    constructor() : this(defaultService, System.getenv("NOTIFICATION_SEND_ENABLED") == "true")

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        if (!enabled) {
            output.write("{\"enabled\":false}".toByteArray())
            return
        }
        var processed = 0
        var overdue = 0L
        var finalFailures = 0
        var pending = 0L
        var oldestDelaySeconds = 0L
        var recoveredLeases = 0
        var safetyBlocked = 0
        do {
            val result = service.dispatch(100)
            processed += result.processed
            overdue = result.overdue
            finalFailures += result.finalFailures
            pending = result.pending
            oldestDelaySeconds = result.oldestDelaySeconds
            recoveredLeases += result.recoveredLeases
            safetyBlocked += result.safetyBlocked
            if (result.processed < 100 && result.resolved < 10) break
        } while (context.remainingTimeInMillis > 30_000)
        println("""{"_aws":{"Timestamp":${System.currentTimeMillis()},"CloudWatchMetrics":[{"Namespace":"Yappplus/Notifications","Dimensions":[["Environment"]],"Metrics":[{"Name":"NotificationOverdue","Unit":"Count"},{"Name":"NotificationFinalFailures","Unit":"Count"},{"Name":"NotificationPending","Unit":"Count"},{"Name":"NotificationOldestDelaySeconds","Unit":"Seconds"},{"Name":"NotificationLeaseRecovered","Unit":"Count"},{"Name":"NotificationSafetyBlocked","Unit":"Count"}]}]},"Environment":"${System.getenv("ENVIRONMENT") ?: "unknown"}","NotificationOverdue":$overdue,"NotificationFinalFailures":$finalFailures,"NotificationPending":$pending,"NotificationOldestDelaySeconds":$oldestDelaySeconds,"NotificationLeaseRecovered":$recoveredLeases,"NotificationSafetyBlocked":$safetyBlocked,"Processed":$processed}""")
        output.write("{\"processed\":$processed,\"overdue\":$overdue}".toByteArray())
    }

    private companion object {
        val defaultService: NotificationService by lazy {
            SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run()
                .getBean(NotificationService::class.java)
        }
    }
}
