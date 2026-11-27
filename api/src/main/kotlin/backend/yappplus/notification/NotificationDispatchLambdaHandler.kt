package backend.yappplus.notification

import backend.yappplus.YappplusApplication
import backend.yappplus.notification.application.NotificationService
import backend.yappplus.post.application.PostPushService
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
    private val postPushService: PostPushService? = null,
) : RequestStreamHandler {
    constructor() : this(defaultContext.getBean(NotificationService::class.java),
        System.getenv("NOTIFICATION_SEND_ENABLED") == "true", defaultContext.getBean(PostPushService::class.java))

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
        var postProcessed = 0
        var postOverdue = 0L
        var postPending = 0L
        var postFailures = 0
        var postRecovered = 0
        var postSafetyBlocked = 0
        var postDispatchErrors = 0
        var deferredPostError: Throwable? = null
        do {
            if (context.remainingTimeInMillis <= 60_000) break
            var postError: Throwable? = null
            val post = try {
                if (context.remainingTimeInMillis > 120_000)
                    postPushService?.dispatch(100) { context.remainingTimeInMillis > 120_000 }
                else null
            } catch (error: Throwable) {
                postError = error
                postDispatchErrors++
                null
            }
            if (post != null) {
                postProcessed += post.processed
                postOverdue = post.overdue
                postPending = post.pending
                postFailures += post.finalFailures
                postRecovered += post.recoveredLeases
                postSafetyBlocked += post.safetyBlocked
            }
            // A post failure must not skip the normal notification batch. Rethrow after it for the Lambda DLQ/alarm.
            val normal = if (context.remainingTimeInMillis > 60_000) service.dispatch(100) else null
            if (normal != null) {
                processed += normal.processed
                overdue = normal.overdue
                finalFailures += normal.finalFailures
                pending = normal.pending
                oldestDelaySeconds = normal.oldestDelaySeconds
                recoveredLeases += normal.recoveredLeases
                safetyBlocked += normal.safetyBlocked
            }
            if (postError != null) {
                deferredPostError = postError
                break
            }
            if ((post == null || (post.processed < 100 && post.resolved < 10)) &&
                (normal == null || (normal.processed < 100 && normal.resolved < 10))) break
        } while (context.remainingTimeInMillis > 60_000)
        println("""{"_aws":{"Timestamp":${System.currentTimeMillis()},"CloudWatchMetrics":[{"Namespace":"Yappplus/Notifications","Dimensions":[["Environment"]],"Metrics":[{"Name":"NotificationOverdue","Unit":"Count"},{"Name":"NotificationFinalFailures","Unit":"Count"},{"Name":"NotificationPending","Unit":"Count"},{"Name":"NotificationOldestDelaySeconds","Unit":"Seconds"},{"Name":"NotificationLeaseRecovered","Unit":"Count"},{"Name":"NotificationSafetyBlocked","Unit":"Count"},{"Name":"PostPushOverdue","Unit":"Count"},{"Name":"PostPushPending","Unit":"Count"},{"Name":"PostPushFinalFailures","Unit":"Count"},{"Name":"PostPushLeaseRecovered","Unit":"Count"},{"Name":"PostPushSafetyBlocked","Unit":"Count"},{"Name":"PostPushDispatchErrors","Unit":"Count"}]}]},"Environment":"${System.getenv("ENVIRONMENT") ?: "unknown"}","NotificationOverdue":$overdue,"NotificationFinalFailures":$finalFailures,"NotificationPending":$pending,"NotificationOldestDelaySeconds":$oldestDelaySeconds,"NotificationLeaseRecovered":$recoveredLeases,"NotificationSafetyBlocked":$safetyBlocked,"PostPushOverdue":$postOverdue,"PostPushPending":$postPending,"PostPushFinalFailures":$postFailures,"PostPushLeaseRecovered":$postRecovered,"PostPushSafetyBlocked":$postSafetyBlocked,"PostPushDispatchErrors":$postDispatchErrors,"Processed":$processed,"PostProcessed":$postProcessed}""")
        if (deferredPostError != null) throw deferredPostError
        output.write("{\"processed\":$processed,\"postProcessed\":$postProcessed,\"overdue\":$overdue,\"postOverdue\":$postOverdue}".toByteArray())
    }

    private companion object {
        val defaultContext by lazy {
            SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run()
        }
    }
}
