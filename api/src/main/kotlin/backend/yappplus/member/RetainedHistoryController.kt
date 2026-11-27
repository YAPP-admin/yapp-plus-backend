package backend.yappplus.member

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.UserId
import backend.yappplus.user.application.RetainedHistoryPage
import backend.yappplus.user.application.RetainedHistoryService
import backend.yappplus.user.application.RetainedHistoryUserNotFoundException
import backend.yappplus.user.application.RetainedHistoryUnavailableException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/admin/users/{userId}/retained-history")
@SecurityRequirement(name = "staffBearerAuth")
class RetainedHistoryController(private val service: RetainedHistoryService) {
    @GetMapping
    @Operation(summary = "탈퇴 사용자 보존 사유 이력 조회", description = "인증된 운영진이 현행 ATTENDANCE_SUBMISSION 사전보고·심사·가입 신청·출결·팀 사진 판단의 원문 사유를 시간순으로 조회한다. 구형 출결 보고 구조는 조회하지 않는다. 이름·전화번호·OIDC 식별자는 제공하지 않는다.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "조회 성공; 이력이 없으면 빈 목록"),
        ApiResponse(responseCode = "401", description = "운영진 인증 실패"),
        ApiResponse(responseCode = "404", description = "사용자 없음"),
        ApiResponse(responseCode = "503", description = "보존 이력 저장소 오류"),
    ])
    fun find(
        @PathVariable userId: Long,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "20") size: Int,
    ): RetainedHistoryPage = service.find(UserId(userId), cursor, size)

    @ExceptionHandler(RetainedHistoryUserNotFoundException::class)
    fun missing(exception: RetainedHistoryUserNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("USER_NOT_FOUND", exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(exception: IllegalArgumentException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_HISTORY_REQUEST", exception.message))

    @ExceptionHandler(RetainedHistoryUnavailableException::class)
    fun unavailable(exception: RetainedHistoryUnavailableException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse("RETAINED_HISTORY_UNAVAILABLE", exception.message))
}
