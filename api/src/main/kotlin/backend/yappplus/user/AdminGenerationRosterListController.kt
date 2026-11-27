package backend.yappplus.user

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.application.GenerationRosterListItem
import backend.yappplus.user.application.GenerationRosterNotFoundException
import backend.yappplus.user.application.GenerationRosterQueryFailedException
import backend.yappplus.user.application.InvalidGenerationRosterListRequestException
import backend.yappplus.user.application.ListGenerationRosterUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

data class GenerationRosterListResponse(
    val items: List<GenerationRosterListEntryResponse>,
    val nextCursor: String?,
)

data class GenerationRosterListEntryResponse(
    val rosterEntryId: Long,
    val name: String,
    @field:Schema(description = "E.164 형식")
    val phoneNumber: String,
    val generationId: Long,
    @field:Schema(nullable = true)
    val position: Position?,
    @field:Schema(nullable = true, allowableValues = ["PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF"])
    val role: GenerationRosterRole?,
    @field:Schema(allowableValues = ["AVAILABLE"])
    val status: GenerationRosterEntryStatus,
)

@RestController
@Tag(name = "Admin Generation Roster", description = "기수 사전 명단 조회")
@SecurityRequirement(name = "staffBearerAuth")
class AdminGenerationRosterListController(private val listRoster: ListGenerationRosterUseCase) {
    @Operation(
        summary = "기수의 사용 가능한 사전 명단 조회",
        description = "지정 기수의 AVAILABLE 명단만 원래 등록 시각 내림차순으로 20건씩 조회한다. MATCHED·CANCELLED와 개인정보 비식별화 행은 반환하지 않는다. 기존 명단의 직군·역할은 null일 수 있다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "조회 성공"),
        ApiResponse(responseCode = "400", description = "INVALID_ROSTER_LIST_REQUEST"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "404", description = "GENERATION_NOT_FOUND"),
        ApiResponse(responseCode = "500", description = "ROSTER_QUERY_FAILED"),
    )
    @GetMapping("/api/admin/generations/{generationId}/roster-entries")
    fun list(
        @PathVariable generationId: Long,
        @Parameter(description = "이전 응답의 nextCursor. 해당 기수에서만 유효하다.", `in` = ParameterIn.QUERY)
        @RequestParam(required = false) cursor: String?,
    ): GenerationRosterListResponse = listRoster.list(generationId, cursor).let { page ->
        GenerationRosterListResponse(page.items.map(GenerationRosterListItem::toResponse), page.nextCursor)
    }

    @ExceptionHandler(InvalidGenerationRosterListRequestException::class, MethodArgumentTypeMismatchException::class)
    fun invalid(exception: RuntimeException): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("INVALID_ROSTER_LIST_REQUEST", exception.message))

    @ExceptionHandler(GenerationRosterNotFoundException::class)
    fun notFound(exception: GenerationRosterNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(GenerationRosterQueryFailedException::class)
    fun queryFailed(exception: GenerationRosterQueryFailedException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("ROSTER_QUERY_FAILED", exception.message))
}

private fun GenerationRosterListItem.toResponse() = GenerationRosterListEntryResponse(
    rosterEntryId, name, phoneNumber, generationId, position, role, status,
)
