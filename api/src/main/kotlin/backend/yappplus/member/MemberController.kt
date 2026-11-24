package backend.yappplus.member

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.member.application.ApproveMemberCommand
import backend.yappplus.member.application.InvalidMemberApprovalException
import backend.yappplus.member.application.MemberApprovalService
import backend.yappplus.member.application.MemberApprovalQueryUnavailableException
import backend.yappplus.member.application.MemberApprovalType
import backend.yappplus.member.application.MembershipApprovalSelection
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberDetailView
import backend.yappplus.member.application.MemberMembershipView
import backend.yappplus.member.application.MemberNotFoundException
import backend.yappplus.member.application.PendingMemberView
import backend.yappplus.member.application.RejectMemberCommand
import backend.yappplus.member.application.RosterCandidateView
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.user.MemberRole
import backend.yappplus.user.Position
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

data class PendingMemberListResponse(
    val items: List<PendingMemberView>,
    val nextCursor: String?,
)

data class ApproveMemberRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["ROSTER", "MANUAL"])
    val approvalType: MemberApprovalType,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF"])
    val role: MembershipApprovalSelection,
    val position: Position? = null,
    val phoneNumber: String? = null,
    val generationId: Long? = null,
    val rosterEntryId: Long? = null,
)

data class RejectMemberRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "사전 확인된 활동 대상자가 아닙니다.")
    val reason: String,
)

data class MemberDetailResponse(
    val memberId: Long,
    val userId: Long,
    val name: String?,
    val phoneNumber: String?,
    val accountDeleted: Boolean,
    val signedUpAt: Instant,
    val reviewStatus: String,
    val role: MemberRole?,
    val memberships: List<MemberMembershipResponse>,
    val rejectionReason: String?,
)

data class MemberMembershipResponse(
    val generationId: Long,
    val joinedAs: String,
    val status: String,
    val position: Position?,
)

@RestController
@RequestMapping("/api/admin/membership-approvals")
@Tag(name = "Admin Membership Approvals", description = "가입 대기 회원의 명단 매칭·수동 승인·거절")
@SecurityRequirement(name = "staffBearerAuth")
class MemberController(
    private val service: MemberApprovalService,
) {
    @Operation(summary = "가입 심사 회원 목록 조회", description = "삭제되지 않은 PENDING·REJECTED 회원을 가입 시각·회원 ID 오름차순으로 조회한다. 상태 필터를 생략하면 두 상태를 함께 조회한다.")
    @ApiResponses(
        value = [
            ApiResponse(responseCode = "200", description = "조회 성공"),
            ApiResponse(responseCode = "401", description = "인증 실패"),
            ApiResponse(responseCode = "500", description = "가입 심사 목록 저장소 조회 실패"),
        ],
    )
    @GetMapping
    fun findPending(
        @Parameter(description = "페이지 크기", `in` = ParameterIn.QUERY, example = "50")
        @RequestParam(defaultValue = "50") size: Int,
        @Parameter(description = "이전 응답의 nextCursor", `in` = ParameterIn.QUERY)
        @RequestParam(required = false) cursor: String?,
        @Parameter(description = "심사 상태 필터. 생략 시 PENDING·REJECTED", `in` = ParameterIn.QUERY, schema = Schema(allowableValues = ["PENDING", "REJECTED"]))
        @RequestParam(required = false) reviewStatus: String?,
    ): PendingMemberListResponse = service.findPending(size, cursor, reviewStatus).let { PendingMemberListResponse(it.items, it.nextCursor) }

    @Operation(summary = "가입 대기 회원 상세 조회")
    @GetMapping("/{memberId}")
    fun findDetail(@PathVariable memberId: Long): MemberDetailResponse = service.findDetail(memberId).toResponse()

    @Operation(summary = "명단 매칭 후보 조회", description = "선택 generation에서 이름과 전화번호가 일치하는 NORMAL·AVAILABLE 후보를 조회한다.")
    @GetMapping("/{memberId}/roster-candidates")
    fun findCandidates(
        @PathVariable memberId: Long,
        @RequestParam generationId: Long,
    ): List<RosterCandidateView> = service.findRosterCandidates(memberId, generationId)

    @Operation(summary = "가입 대기 회원 승인")
    @PostMapping("/{memberId}/approve")
    fun approve(
        @PathVariable memberId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) reviewerStaffId: Long,
        @RequestBody request: ApproveMemberRequest,
    ): MemberDetailResponse = service.approve(
        ApproveMemberCommand(
            memberId = backend.yappplus.user.MemberId(memberId),
            approvalType = request.approvalType,
            role = request.role.memberRole,
            position = request.position,
            phoneNumber = request.phoneNumber,
            generationId = request.generationId,
            rosterEntryId = request.rosterEntryId,
            selectedMembershipStatus = request.role.finalStatus,
        ),
        reviewerStaffId,
    ).toResponse()

    @Operation(summary = "가입 대기 회원 거절")
    @PostMapping("/{memberId}/reject")
    fun reject(
        @PathVariable memberId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) reviewerStaffId: Long,
        @RequestBody request: RejectMemberRequest,
    ): MemberDetailResponse = service.reject(
        RejectMemberCommand(backend.yappplus.user.MemberId(memberId), request.reason),
        reviewerStaffId,
    ).toResponse()

    @ExceptionHandler(MemberNotFoundException::class)
    fun notFound(exception: MemberNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("MEMBER_NOT_FOUND", exception.message))

    @ExceptionHandler(MemberConflictException::class)
    fun conflict(exception: MemberConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("MEMBER_CONFLICT", exception.message))

    @ExceptionHandler(InvalidMemberApprovalException::class, IllegalArgumentException::class)
    fun invalid(exception: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_MEMBER_REQUEST", exception.message))

    @ExceptionHandler(MemberApprovalQueryUnavailableException::class)
    fun queryUnavailable(exception: MemberApprovalQueryUnavailableException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("MEMBER_APPROVAL_UNAVAILABLE", exception.message))
}

private fun MemberDetailView.toResponse(): MemberDetailResponse = MemberDetailResponse(
    memberId = memberId,
    userId = userId,
    name = name,
    phoneNumber = phoneNumber,
    accountDeleted = accountDeleted,
    signedUpAt = signedUpAt,
    reviewStatus = reviewStatus.name,
    role = role,
    memberships = memberships.map(MemberMembershipView::toResponse),
    rejectionReason = rejectionReason,
)

private fun MemberMembershipView.toResponse(): MemberMembershipResponse = MemberMembershipResponse(
    generationId = generationId,
    joinedAs = joinedAs.name,
    status = status.name,
    position = position,
)
