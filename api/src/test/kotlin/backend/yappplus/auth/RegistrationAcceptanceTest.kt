package backend.yappplus.auth

import backend.yappplus.ApiTestContainerConfiguration
import backend.yappplus.YappplusApplication
import backend.yappplus.auth.application.OidcIdentity
import backend.yappplus.auth.application.RegistrationTokenPort
import backend.yappplus.user.OidcProvider
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import jakarta.servlet.http.Cookie
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@SpringBootTest(
    classes = [YappplusApplication::class],
    properties = [
        "yappplus.client.web-app-origin=https://web.example.test",
        "yappplus.client.cors-allowed-origins=https://web.example.test",
        "yappplus.client.android-auth-return-uri=yappplus://auth/callback",
    ],
)
@AutoConfigureMockMvc
@Import(ApiTestContainerConfiguration::class)
@ApplyExtension(SpringExtension::class)
internal class RegistrationAcceptanceTest @Autowired constructor(
    private val mockMvc: MockMvc,
    private val registrationTokens: RegistrationTokenPort,
    private val jdbc: JdbcTemplate,
) : BehaviorSpec({
    fun cleanRegistrationRows() {
        val users = "SELECT id FROM users WHERE oidc_subject LIKE 'registration-acceptance-%'"
        jdbc.update("DELETE FROM member_review_histories WHERE member_id IN (SELECT id FROM members WHERE user_id IN ($users))")
        jdbc.update("DELETE FROM members WHERE user_id IN ($users)")
        jdbc.update("DELETE FROM auth_sessions WHERE user_id IN ($users)")
        jdbc.update("DELETE FROM users WHERE oidc_subject LIKE 'registration-acceptance-%'")
        jdbc.update("DELETE FROM registration_tokens WHERE oidc_subject LIKE 'registration-acceptance-%'")
    }

    beforeSpec { cleanRegistrationRows() }
    afterSpec { cleanRegistrationRows() }

    fun issue(subject: String): String = registrationTokens.issue(
        OidcIdentity(OidcProvider.KAKAO, subject, null),
        Instant.now().plusSeconds(600),
    ).token

    given("유효한 가입 토큰과 잘못된 이름·전화번호") {
        val token = issue("registration-acceptance-invalid")

        `when`("두 필드가 잘못된 요청을 제출하면") {
            then("필드 오류를 반환하고 수정한 요청에서 같은 토큰으로 가입한다") {
                mockMvc.perform(
                    post("/api/users").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"registrationToken":"$token","name":" ","phoneNumber":"010-1234-5678"}"""),
                ).andExpect(status().isBadRequest)
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
                    .andExpect(jsonPath("$.fieldErrors[1].field").value("phoneNumber"))

                mockMvc.perform(
                    post("/api/users").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"registrationToken":"$token","name":"수정 사용자","phoneNumber":"+821011119001"}"""),
                ).andExpect(status().isOk)
                jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users WHERE oidc_subject = ?",
                    Int::class.java,
                    "registration-acceptance-invalid",
                ) shouldBe 1
            }
        }
    }

    given("이미 등록된 전화번호와 신규 가입 토큰") {
        val existingToken = issue("registration-acceptance-existing")
        mockMvc.perform(
            post("/api/users").contentType(MediaType.APPLICATION_JSON)
                .content("""{"registrationToken":"$existingToken","name":"기존 사용자","phoneNumber":"+821011119002"}"""),
        ).andExpect(status().isOk)
        val newToken = issue("registration-acceptance-duplicate")

        `when`("중복 번호로 가입하면") {
            then("409 전화번호 필드 오류 후 다른 번호로 재시도해 가입한다") {
                mockMvc.perform(
                    post("/api/users").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"registrationToken":"$newToken","name":"새 사용자","phoneNumber":"+821011119002"}"""),
                ).andExpect(status().isConflict)
                    .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("phoneNumber"))
                    .andExpect(jsonPath("$.fieldErrors[0].code").value("ALREADY_EXISTS"))

                mockMvc.perform(
                    post("/api/users").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"registrationToken":"$newToken","name":"새 사용자","phoneNumber":"+821011119003"}"""),
                ).andExpect(status().isOk)
            }
        }
    }

    given("웹 가입 쿠키와 유효한 입력") {
        val token = issue("registration-acceptance-web")

        then("쿠키 토큰을 소비해 갱신 쿠키를 발급한다") {
            mockMvc.perform(
                post("/api/users").contentType(MediaType.APPLICATION_JSON)
                    .cookie(Cookie("yapp_registration_token", token))
                    .content("""{"name":"웹 가입자","phoneNumber":"+821011119004"}"""),
            ).andExpect(status().isOk)
                .andExpect(cookie().maxAge("yapp_registration_token", 0))
                .andExpect(cookie().exists("yapp_refresh_token"))
        }
    }
})
