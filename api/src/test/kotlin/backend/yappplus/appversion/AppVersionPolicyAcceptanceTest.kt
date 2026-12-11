package backend.yappplus.appversion

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@SpringBootTest(classes = [YappplusApplication::class], properties = ["spring.application.name=app-version-policy-test"])
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class AppVersionPolicyAcceptanceTest @Autowired constructor(
    mvc: MockMvc,
    jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) : FunSpec({
    val path = "/api/app-versions/minimum"
    val tx = TransactionTemplate(transactionManager)

    fun read(platform: String) = mvc.perform(get(path).param("platform", platform))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))

    test("미인증 앱이 플랫폼별 초기 정책을 읽고 기준 변경을 즉시 확인한다") {
        tx.executeWithoutResult { status ->
            try {
                listOf("android", "ios").forEach { platform ->
                    read(platform).andExpect(status().isOk)
                        .andExpect(jsonPath("$.platform").value(platform))
                        .andExpect(jsonPath("$.minimumBuildVersion").value(0))
                }
                jdbc.update("UPDATE app_version_policies SET minimum_build_version = 100 WHERE platform = 'android'")
                read("android").andExpect(status().isOk)
                    .andExpect(jsonPath("$.minimumBuildVersion").value(100))
                read("ios").andExpect(status().isOk)
                    .andExpect(jsonPath("$.minimumBuildVersion").value(0))
            } finally {
                status.setRollbackOnly()
            }
        }
    }

    test("플랫폼 누락 또는 미지원은 400으로 응답한다") {
        mvc.perform(get(path)).andExpect(status().isBadRequest)
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.code").value("INVALID_APP_PLATFORM"))
        read("windows").andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_APP_PLATFORM"))
    }

    test("정책 행이 사라지면 503으로 응답한다") {
        tx.executeWithoutResult { status ->
            try {
                jdbc.update("DELETE FROM app_version_policies WHERE platform = 'ios'")
                read("ios").andExpect(status().isServiceUnavailable)
                    .andExpect(jsonPath("$.code").value("APP_VERSION_POLICY_UNAVAILABLE"))
            } finally {
                status.setRollbackOnly()
            }
        }
    }

    test("중복 플랫폼 미지원 플랫폼 음수 정책을 DB에서 거부한다") {
        listOf(
            "INSERT INTO app_version_policies VALUES ('android', 1)",
            "INSERT INTO app_version_policies VALUES ('windows', 1)",
            "UPDATE app_version_policies SET minimum_build_version = -1 WHERE platform = 'ios'",
        ).forEach { sql ->
            shouldThrow<DataIntegrityViolationException> { tx.executeWithoutResult { jdbc.update(sql) } }
        }
    }
})
