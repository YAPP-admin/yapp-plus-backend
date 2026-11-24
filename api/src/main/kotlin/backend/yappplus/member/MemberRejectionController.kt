package backend.yappplus.member

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.member.application.InvalidMemberApprovalException
import backend.yappplus.member.application.MemberApprovalService
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberNotFoundException
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.user.InvalidMemberRejectionReasonException
import backend.yappplus.user.MemberId
import backend.yappplus.user.MemberRejectionReasonViolation
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.PathVariable
import tools.jackson.databind.annotation.JsonDeserialize

@JsonDeserialize(using = RejectMemberRequestDeserializer::class)
data class RejectMemberRequest(
    @field:Schema(
        requiredMode = Schema.RequiredMode.REQUIRED,
        minLength = 1,
        description = "필수 문자열. CRLF/CR을 LF로 통일하고 앞뒤 Unicode 공백을 제거한 후 1~2,000 Unicode 코드포인트. 정규화 전 원문 길이에 maxLength를 적용하지 않는다. 내부 LF/TAB·특수문자·이모지는 허용하고 그 외 C0/C1 제어문자는 금지한다.",
        example = "사전 확인된 활동 대상자가 아닙니다.",
    )
    val reason: String,
)

/** Keeps rejection-specific malformed JSON handling separate from approval endpoints. */
@RestController
@RequestMapping("/api/admin/membership-approvals")
@Tag(name = "Admin Membership Approvals", description = "가입 대기 회원의 명단 매칭·수동 승인·거절")
@SecurityRequirement(name = "staffBearerAuth")
class MemberRejectionController(private val service: MemberApprovalService) {
    @Operation(
        summary = "가입 대기 회원 거절",
        description = "reason을 정규화한 뒤 Member·감사 이력·응답에 같은 값을 기록한다. 반려 사유 입력 오류는 400 INVALID_MEMBER_REQUEST이며, 누락/null/빈 값/공백만: 반려 사유를 입력해 주세요. / 정규화 후 2,000 코드포인트 초과: 반려 사유는 2,000자 이하로 입력해 주세요. / 문자열 외 타입: 반려 사유는 문자열로 입력해 주세요. / 금지 제어문자: 반려 사유에 허용되지 않는 문자가 포함되어 있습니다. / 잘못된 JSON·Unicode 형식: 요청 형식을 확인해 주세요. 기존 상태·대상 등 비즈니스 오류는 별도 기존 계약을 유지한다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "거절 결과와 정규화된 사유 반환"),
        ApiResponse(responseCode = "400", description = "INVALID_MEMBER_REQUEST"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "404", description = "MEMBER_NOT_FOUND"),
        ApiResponse(responseCode = "409", description = "MEMBER_CONFLICT"),
    )
    @PostMapping("/{memberId}/reject")
    fun reject(
        @PathVariable memberId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) reviewerStaffId: Long,
        @RequestBody request: RejectMemberRequest,
    ): MemberDetailResponse = service.reject(RejectMemberCommand(MemberId(memberId), request.reason), reviewerStaffId).toResponse()

    @ExceptionHandler(InvalidMemberRejectionReasonException::class)
    fun invalidReason(exception: InvalidMemberRejectionReasonException): ResponseEntity<ErrorResponse> = invalidBody(
        when (exception.violation) {
            MemberRejectionReasonViolation.EMPTY -> "반려 사유를 입력해 주세요."
            MemberRejectionReasonViolation.TOO_LONG -> "반려 사유는 2,000자 이하로 입력해 주세요."
            MemberRejectionReasonViolation.CONTROL_CHARACTER -> "반려 사유에 허용되지 않는 문자가 포함되어 있습니다."
            MemberRejectionReasonViolation.INVALID_UNICODE -> "요청 형식을 확인해 주세요."
        },
    )

    @ExceptionHandler(InvalidRejectMemberRequestException::class)
    internal fun invalidRequest(exception: InvalidRejectMemberRequestException): ResponseEntity<ErrorResponse> =
        invalidBody(exception.error.message)

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(exception: HttpMessageNotReadableException): ResponseEntity<ErrorResponse> {
        val requestError = generateSequence(exception as Throwable) { it.cause }
            .filterIsInstance<InvalidRejectMemberRequestException>().firstOrNull()
        return invalidBody(requestError?.error?.message ?: "요청 형식을 확인해 주세요.")
    }

    @ExceptionHandler(MemberNotFoundException::class)
    fun notFound(exception: MemberNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("MEMBER_NOT_FOUND", exception.message))

    @ExceptionHandler(MemberConflictException::class)
    fun conflict(exception: MemberConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("MEMBER_CONFLICT", exception.message))

    @ExceptionHandler(InvalidMemberApprovalException::class, IllegalArgumentException::class)
    fun invalid(exception: RuntimeException): ResponseEntity<ErrorResponse> = invalidBody(exception.message)

    private fun invalidBody(message: String?): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_MEMBER_REQUEST", message))
}
