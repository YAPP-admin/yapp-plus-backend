package backend.yappplus.auth

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.hamcrest.Matchers.containsString
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

private const val ALLOWED_CORS_ORIGINS =
    "http://localhost:3000,http://localhost:3001,http://localhost:3002,http://localhost:3003,http://localhost:3004,https://yapp-plus-web.vercel.app,https://yapp-plus-admin.vercel.app"

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.cors-allowed-origins=$ALLOWED_CORS_ORIGINS",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class CorsAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
) : FunSpec({
    val allowedOrigins = ALLOWED_CORS_ORIGINS.split(',')

    test("등록된 localhost와 웹·어드민 HTTPS origin의 API preflight를 허용한다") {
        allowedOrigins.forEach { origin ->
            mockMvc.perform(
                options("/api/sessions/current-week")
                    .header(HttpHeaders.ORIGIN, origin)
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization,Content-Type"),
            )
                .andExpect(status().isOk)
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("GET")))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("Authorization")))
        }
    }

    test("등록되지 않은 port·loopback·유사 도메인과 HTTP origin의 API preflight를 거부한다") {
        listOf(
            "http://localhost:3005", "http://127.0.0.1:3000",
            "http://yapp-plus-web.vercel.app", "http://yapp-plus-admin.vercel.app",
            "https://yapp-plus-web.vercel.app.evil.example", "https://yapp-plus-admin.vercel.app.evil.example",
        ).forEach { origin ->
            mockMvc.perform(
                options("/api/sessions/current-week")
                    .header(HttpHeaders.ORIGIN, origin)
                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"),
            )
                .andExpect(status().isForbidden)
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        }
    }
})
