package backend.yappplus.user

import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.user.application.AdminGenerationQueryFailedException
import backend.yappplus.user.application.ListAdminGenerationsUseCase
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

data class UserGenerationListResponse(
    @field:Schema(description = "기수 번호 내림차순의 전체 기수. 없으면 빈 배열", requiredMode = Schema.RequiredMode.REQUIRED)
    val generations: List<UserGenerationListItemResponse>,
)

data class UserGenerationListItemResponse(
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val generationId: Long,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val generationNumber: Int,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED) val generationName: String,
)

@RestController
@Tag(name = "User Generations", description = "앱 기수 목록")
@SecurityRequirement(name = "userBearerAuth")
class UserGenerationListController(private val listGenerations: ListAdminGenerationsUseCase) {
    @Operation(
        summary = "앱 전체 기수 목록 조회",
        description = "승인된 앱 사용자에게 소속과 활동 기간에 관계없이 과거·현재·미래의 전체 기수를 번호 내림차순으로 반환한다. 페이지네이션 없이 반환하며, 등록된 기수가 없으면 빈 배열이다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "전체 기수 목록 조회 성공"),
        ApiResponse(responseCode = "500", description = "GENERATION_QUERY_FAILED"),
    )
    @GetMapping("/api/generations")
    fun list(): UserGenerationListResponse = UserGenerationListResponse(
        listGenerations.list().map {
            UserGenerationListItemResponse(it.generationId.value, it.generationNumber, it.generationName)
        },
    )

    @ExceptionHandler(AdminGenerationQueryFailedException::class)
    fun queryFailed(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ErrorResponse(ApiErrorCode.GENERATION_QUERY_FAILED.name, "Generation query failed."))
}
