package backend.yappplus.notification

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.notification.application.NotificationStorageException
import backend.yappplus.notification.application.UserNotificationListService
import io.kotest.core.spec.style.FunSpec
import org.mockito.Mockito
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class UserNotificationControllerTest : FunSpec({
    test("저장소 조회 장애를 503 코드로 변환한다") {
        val service = Mockito.mock(UserNotificationListService::class.java)
        Mockito.`when`(service.find(7, null)).thenThrow(NotificationStorageException(IllegalStateException("storage")))
        val mvc = MockMvcBuilders.standaloneSetup(UserNotificationController(service)).build()
        mvc.perform(get("/api/users/me/notifications").requestAttr(AUTHENTICATED_USER_ID_ATTRIBUTE, 7L))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("NOTIFICATION_UNAVAILABLE"))
    }
})
