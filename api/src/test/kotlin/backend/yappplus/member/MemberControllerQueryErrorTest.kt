package backend.yappplus.member

import backend.yappplus.member.application.MemberApprovalQueryUnavailableException
import backend.yappplus.member.application.MemberApprovalService
import io.kotest.core.spec.style.FunSpec
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class MemberControllerQueryErrorTest : FunSpec({
    test("가입 심사 목록 저장소 실패를 안전한 500 코드로 응답한다") {
        val service = mock(MemberApprovalService::class.java)
        `when`(service.findPending(50, null, null)).thenThrow(MemberApprovalQueryUnavailableException())
        val mockMvc = MockMvcBuilders.standaloneSetup(MemberController(service)).build()

        mockMvc.perform(get("/api/admin/membership-approvals"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("MEMBER_APPROVAL_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").value("Membership approval list is unavailable."))
    }
})
