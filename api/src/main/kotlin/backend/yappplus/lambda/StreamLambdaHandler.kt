package backend.yappplus.lambda

import backend.yappplus.YappplusApplication
import com.amazonaws.serverless.exceptions.ContainerInitializationException
import com.amazonaws.serverless.proxy.internal.LambdaContainerHandler
import com.amazonaws.serverless.proxy.model.AwsProxyResponse
import com.amazonaws.serverless.proxy.model.HttpApiV2ProxyRequest
import com.amazonaws.serverless.proxy.spring.SpringBootLambdaContainerHandler
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestStreamHandler
import java.io.InputStream
import java.io.OutputStream

class StreamLambdaHandler : RequestStreamHandler {
    override fun handleRequest(input: InputStream, output: OutputStream, context: Context) {
        handler.proxyStream(input, output, context)
    }

    companion object {
        init {
            LambdaContainerHandler.getContainerConfig().addBinaryContentTypes(
                "application/javascript",
                "text/javascript",
                "text/css",
            )
        }

        private val handler: SpringBootLambdaContainerHandler<HttpApiV2ProxyRequest, AwsProxyResponse> =
            try {
                SpringBootLambdaContainerHandler.getHttpApiV2ProxyHandler(YappplusApplication::class.java)
            } catch (exception: ContainerInitializationException) {
                throw IllegalStateException("Could not initialize the Spring Boot Lambda container.", exception)
            }
    }
}
