package backend.yappplus.user

import backend.yappplus.auth.ErrorResponse
import backend.yappplus.staff.STAFF_ID_ATTRIBUTE
import backend.yappplus.user.application.GenerationRosterConflictException
import backend.yappplus.user.application.GenerationRosterFieldError
import backend.yappplus.user.application.GenerationRosterInput
import backend.yappplus.user.application.GenerationRosterNotFoundException
import backend.yappplus.user.application.GenerationRosterPersistenceException
import backend.yappplus.user.application.GenerationRosterRegistrationResult
import backend.yappplus.user.application.InvalidGenerationRosterException
import backend.yappplus.user.application.RegisterGenerationRosterCommand
import backend.yappplus.user.application.RegisterGenerationRosterUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class RegisterGenerationRosterRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val generationId: Long? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "1~1000행")
    val entries: List<GenerationRosterEntryRequest>? = null,
)

data class GenerationRosterEntryRequest(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val clientRowId: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val generationId: Long? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val name: String? = null,
    @field:Schema(description = "010-1234-5678 형식", requiredMode = Schema.RequiredMode.REQUIRED)
    val phoneNumber: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["PM", "DESIGN", "ANDROID", "IOS", "WEB", "MOBILE", "SERVER", "AI_NATIVE"])
    val position: String? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = ["PLAYER", "OB", "COMPLETED_MEMBER", "DEFERRED", "STAFF"])
    val role: String? = null,
)

data class GenerationRosterRegistrationErrorResponse(
    val code: String,
    val message: String?,
    val fieldErrors: List<GenerationRosterFieldError>,
)

@RestController
@RequestMapping("/api/admin/generations/{generationId}/roster-registrations")
@Tag(name = "Admin Generation Roster", description = "기수 사전 명단 일괄 등록")
@SecurityRequirement(name = "staffBearerAuth")
class AdminGenerationRosterController(
    private val registerRoster: RegisterGenerationRosterUseCase,
) {
    @Operation(summary = "기수 사전 명단 일괄 등록", description = "1~1000개 행을 원자적으로 등록하고 기존 AVAILABLE 행을 정정한다. 가입 승인은 별도 API에서 수행한다.")
    @ApiResponses(
        ApiResponse(responseCode = "201", description = "일괄 등록 성공"),
        ApiResponse(responseCode = "400", description = "요청 JSON 구조 오류"),
        ApiResponse(responseCode = "401", description = "Staff 인증 실패"),
        ApiResponse(responseCode = "404", description = "GENERATION_NOT_FOUND"),
        ApiResponse(responseCode = "409", description = "ROSTER_CONFLICT"),
        ApiResponse(responseCode = "500", description = "ROSTER_PERSISTENCE_FAILED"),
        ApiResponse(
            responseCode = "422",
            description = "ROSTER_VALIDATION_FAILED",
            content = [Content(mediaType = "application/json", schema = Schema(implementation = GenerationRosterRegistrationErrorResponse::class))],
        ),
    )
    @PostMapping
    fun register(
        @PathVariable generationId: Long,
        @RequestAttribute(STAFF_ID_ATTRIBUTE) actorStaffId: Long,
        @RequestBody request: RegisterGenerationRosterRequest,
    ): ResponseEntity<GenerationRosterRegistrationResult> {
        val result = registerRoster.register(
            RegisterGenerationRosterCommand(
                pathGenerationId = generationId,
                generationId = request.generationId,
                entries = request.entries?.map {
                    GenerationRosterInput(it.clientRowId, it.generationId, it.name, it.phoneNumber, it.position, it.role)
                },
                actorStaffId = actorStaffId,
            ),
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(result)
    }

    @ExceptionHandler(InvalidGenerationRosterException::class)
    fun invalid(exception: InvalidGenerationRosterException): ResponseEntity<GenerationRosterRegistrationErrorResponse> =
        ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(
            GenerationRosterRegistrationErrorResponse("ROSTER_VALIDATION_FAILED", exception.message, exception.errors),
        )

    @ExceptionHandler(GenerationRosterNotFoundException::class)
    fun notFound(exception: GenerationRosterNotFoundException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("GENERATION_NOT_FOUND", exception.message))

    @ExceptionHandler(GenerationRosterConflictException::class)
    fun conflict(exception: GenerationRosterConflictException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse("ROSTER_CONFLICT", exception.message))

    @ExceptionHandler(GenerationRosterPersistenceException::class)
    fun persistenceFailure(exception: GenerationRosterPersistenceException): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse("ROSTER_PERSISTENCE_FAILED", exception.message))
}
