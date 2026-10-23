package backend.yappplus.docs

import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.webjars.WebJarVersionLocator

@RestController
internal class SwaggerUiIndexController {
    private val indexHtml: String = run {
        val path = requireNotNull(WebJarVersionLocator().fullPath("swagger-ui", "index.html"))
        requireNotNull(javaClass.classLoader.getResourceAsStream(path)).use { it.readBytes().toString(Charsets.UTF_8) }
            .replace("./swagger-ui-bundle.js", "./swagger-ui-bundle.js?v=binary-encoding-1")
            .replace("./swagger-ui-standalone-preset.js", "./swagger-ui-standalone-preset.js?v=binary-encoding-1")
    }

    @GetMapping("/swagger-ui/index.html", produces = [MediaType.TEXT_HTML_VALUE])
    fun index(): String = indexHtml
}
