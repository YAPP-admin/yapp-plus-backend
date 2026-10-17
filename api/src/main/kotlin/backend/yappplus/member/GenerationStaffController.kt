package backend.yappplus.member

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.member.application.GenerationStaffManagementService
import backend.yappplus.member.application.GenerationStaffView
import backend.yappplus.member.application.GrantGenerationStaffCommand
import backend.yappplus.member.application.MemberConflictException
import backend.yappplus.member.application.MemberNotFoundException
import backend.yappplus.user.GenerationAuthorityCode
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class GrantGenerationStaffRequest(val userId: Long)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/staff")
@Tag(name = "Admin Staff Management", description = "기수별 운영진 권한 관리")
@SecurityRequirement(name = "bearerAuth")
@RequiresGlobalAuthority(GenerationAuthorityCode.STAFF_MANAGE)
internal class GenerationStaffController(
    private val service: GenerationStaffManagementService,
) {
    @PostMapping
    @Operation(summary = "기수별 운영진 권한 부여")
    @ApiResponses(value = [ApiResponse(responseCode = "200", description = "권한 부여 성공")])
    fun grant(
        @PathVariable generationId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) grantedByUserId: Long,
        @RequestBody request: GrantGenerationStaffRequest,
    ): GenerationStaffView = service.grant(GrantGenerationStaffCommand(request.userId, generationId), grantedByUserId)

    @DeleteMapping("/{userId}")
    @Operation(summary = "기수별 운영진 권한 회수")
    fun revoke(
        @PathVariable generationId: Long,
        @PathVariable userId: Long,
        @RequestAttribute(STAFF_USER_ID_ATTRIBUTE) revokedByUserId: Long,
    ): GenerationStaffView = service.revoke(userId, generationId, revokedByUserId)

    @ExceptionHandler(MemberConflictException::class)
    fun conflict(exception: MemberConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("STAFF_CONFLICT", exception.message))

    @ExceptionHandler(MemberNotFoundException::class, IllegalArgumentException::class)
    fun invalid(exception: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_STAFF_REQUEST", exception.message))
}
