package backend.yappplus.auth

import backend.yappplus.auth.application.AppleNotificationInvalidException
import backend.yappplus.auth.application.AppleNotificationPort
import backend.yappplus.auth.application.AppleNotificationUnavailableException
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class AppleNotificationControllerTest : FunSpec({
    test("서명 검증을 통과한 알림은 중복 여부와 관계없이 200을 반환한다") {
        var received = ""
        val mvc = MockMvcBuilders.standaloneSetup(AppleNotificationController(AppleNotificationPort { received = it })).build()
        mvc.perform(post("/api/auth/oidc/apple/notifications").contentType(MediaType.APPLICATION_JSON).content("{\"payload\":\"signed-jws\"}"))
            .andExpect(status().isOk)
        received shouldBe "signed-jws"
    }

    test("서명이 유효하지 않은 알림은 400으로 응답한다") {
        val mvc = MockMvcBuilders.standaloneSetup(AppleNotificationController(AppleNotificationPort { throw AppleNotificationInvalidException() })).build()
        mvc.perform(post("/api/auth/oidc/apple/notifications").contentType(MediaType.APPLICATION_JSON).content("{\"payload\":\"forged\"}"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("APPLE_NOTIFICATION_INVALID"))
    }

    test("Apple 공개키 조회 장애는 재시도 가능한 503으로 응답한다") {
        val mvc = MockMvcBuilders.standaloneSetup(AppleNotificationController(AppleNotificationPort { throw AppleNotificationUnavailableException() })).build()
        mvc.perform(post("/api/auth/oidc/apple/notifications").contentType(MediaType.APPLICATION_JSON).content("{\"payload\":\"signed-jws\"}"))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("APPLE_NOTIFICATION_UNAVAILABLE"))
    }

    test("잘못된 JSON 알림은 검증 오류 코드와 400을 반환한다") {
        val mvc = MockMvcBuilders.standaloneSetup(AppleNotificationController(AppleNotificationPort { error("호출되면 안 됨") })).build()
        mvc.perform(post("/api/auth/oidc/apple/notifications").contentType(MediaType.APPLICATION_JSON).content("{"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("APPLE_NOTIFICATION_INVALID"))
    }

    test("알림 저장 실패는 검증 오류와 구분되는 500을 반환한다") {
        val mvc = MockMvcBuilders.standaloneSetup(AppleNotificationController(AppleNotificationPort { error("저장 실패") })).build()
        mvc.perform(post("/api/auth/oidc/apple/notifications").contentType(MediaType.APPLICATION_JSON).content("{\"payload\":\"signed-jws\"}"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("APPLE_NOTIFICATION_FAILED"))
    }
})
