package backend.yappplus.user

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.user.application.FindUserProfileUseCase
import backend.yappplus.user.application.UserProfileGenerationConflictException
import backend.yappplus.user.application.UserProfileNotFoundException
import backend.yappplus.user.application.UserProfileUnavailableException
import backend.yappplus.user.application.UserProfileView
import com.fasterxml.jackson.databind.json.JsonMapper
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class UserProfileControllerTest : FunSpec({
    val mapper = JsonMapper.builder().build()
    test("무소속 사용자 응답에 일곱 키를 모두 표시하고 다섯 값을 명시적으로 null로 둔다") {
        val controller = UserProfileController(FindUserProfileUseCase { UserProfileView(7, "홍길동", null, null, null, null) })
        val result = MockMvcBuilders.standaloneSetup(controller).build()
            .perform(get("/api/users/me").requestAttr(AUTHENTICATED_USER_ID_ATTRIBUTE, 7L))
            .andExpect(status().isOk).andReturn()
        val json = mapper.readTree(result.response.contentAsString)
        json.fieldNames().asSequence().toSet() shouldBe setOf("userId", "name", "membershipStatus", "generationId", "generationNumber", "position", "team")
        listOf("membershipStatus", "generationId", "generationNumber", "position", "team").forEach { json.path(it).isNull shouldBe true }
    }
    test("두 활동 기수 소속의 충돌을 409로 변환한다") {
        val controller = UserProfileController(FindUserProfileUseCase { throw UserProfileGenerationConflictException() })
        MockMvcBuilders.standaloneSetup(controller).build()
            .perform(get("/api/users/me").requestAttr(AUTHENTICATED_USER_ID_ATTRIBUTE, 7L))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("ACTIVE_GENERATION_CONFLICT"))
    }
    test("인증 후 삭제된 사용자 조회를 401로 변환한다") {
        val controller = UserProfileController(FindUserProfileUseCase { throw UserProfileNotFoundException() })
        MockMvcBuilders.standaloneSetup(controller).build()
            .perform(get("/api/users/me").requestAttr(AUTHENTICATED_USER_ID_ATTRIBUTE, 7L))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
    }
    test("프로필 조회 저장소 오류를 503으로 변환한다") {
        val controller = UserProfileController(FindUserProfileUseCase { throw UserProfileUnavailableException(IllegalStateException()) })
        MockMvcBuilders.standaloneSetup(controller).build()
            .perform(get("/api/users/me").requestAttr(AUTHENTICATED_USER_ID_ATTRIBUTE, 7L))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("USER_PROFILE_UNAVAILABLE"))
    }
})
