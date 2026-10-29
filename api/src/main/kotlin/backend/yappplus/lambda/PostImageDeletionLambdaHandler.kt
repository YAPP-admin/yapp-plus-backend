package backend.yappplus.lambda

import backend.yappplus.YappplusApplication
import backend.yappplus.post.application.AdminPostService
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.InputStream
import java.io.OutputStream

/** Scheduled recheck of deleted post objects, including late presigned PUTs. */
class PostImageDeletionLambdaHandler internal constructor(private val service: AdminPostService) : RequestStreamHandler {
    constructor() : this(defaultService)

    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        val checked = service.cleanupDeletedPostImages(100)
        val overdue = service.overdueDeletedPostImageCount()
        val failed = service.failedDeletedPostImageCount()
        println("""{"_aws":{"Timestamp":${System.currentTimeMillis()},"CloudWatchMetrics":[{"Namespace":"Yappplus/Post","Dimensions":[["Environment"]],"Metrics":[{"Name":"PostImageDeletionOverdue","Unit":"Count"},{"Name":"PostImageDeletionFailed","Unit":"Count"}]}]},"Environment":"${System.getenv("ENVIRONMENT") ?: "unknown"}","PostImageDeletionOverdue":$overdue,"PostImageDeletionFailed":$failed,"CheckedCount":$checked}""")
        output.write("""{"checkedCount":$checked,"overdueCount":$overdue,"failedCount":$failed}""".toByteArray())
    }

    private companion object {
        val defaultService: AdminPostService by lazy {
            SpringApplicationBuilder(YappplusApplication::class.java).web(WebApplicationType.NONE).run()
                .getBean(AdminPostService::class.java)
        }
    }
}
