package backend.yappplus.lambda

import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.AppleRevokeJobPort
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.InputStream
import java.io.OutputStream

/** EventBridge scheduled Apple token cleanup and revoke job. No tokens or subjects enter logs. */
class AppleRevokeLambdaHandler internal constructor(private val job: AppleRevokeJobPort) : RequestStreamHandler {
    constructor() : this(defaultJob)

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        val result = job.runOnce()
        println("""{"_aws":{"Timestamp":${System.currentTimeMillis()},"CloudWatchMetrics":[{"Namespace":"Yappplus/Apple","Dimensions":[["Environment"]],"Metrics":[{"Name":"RevokeUnresolved","Unit":"Count"}]}]},"Environment":"${System.getenv("ENVIRONMENT") ?: "unknown"}","RevokeUnresolved":${result.unresolved},"PurgedExpired":${result.purgedExpired},"Processed":${result.processed}}""")
        output.write("""{"purgedExpired":${result.purgedExpired},"processed":${result.processed},"unresolved":${result.unresolved}}""".toByteArray())
    }

    private companion object {
        val defaultJob: AppleRevokeJobPort by lazy {
            SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run()
                .getBean(AppleRevokeJobPort::class.java)
        }
    }
}
