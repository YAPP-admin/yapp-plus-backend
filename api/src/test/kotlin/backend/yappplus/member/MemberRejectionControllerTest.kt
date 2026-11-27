package backend.yappplus.member

import backend.yappplus.member.application.MemberApprovalService
import backend.yappplus.member.application.MemberNotFoundException
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.user.MemberId
import io.kotest.core.spec.style.FunSpec
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class MemberRejectionControllerTest : FunSpec({
    test("기존 회원 없음 오류는 반려 전용 컨트롤러에서도 404 계약을 유지한다") {
        val service = mock(MemberApprovalService::class.java)
        `when`(service.reject(RejectMemberCommand(MemberId(7), "사유"), 9)).thenThrow(MemberNotFoundException(7))
        val mvc = MockMvcBuilders.standaloneSetup(MemberRejectionController(service)).build()
        mvc.perform(post("/api/admin/membership-approvals/7/reject").requestAttr(STAFF_ID_ATTRIBUTE, 9L)
            .contentType(MediaType.APPLICATION_JSON).content("""{"reason":"사유"}"""))
            .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"))
    }
})
