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

data class AdminGenerationListResponse(
    @field:Schema(description = "기수 번호 내림차순의 전체 기수. 없으면 빈 배열", requiredMode = Schema.RequiredMode.REQUIRED)
    val generations: List<AdminGenerationListItemResponse>,
)

data class AdminGenerationListItemResponse(
    @field:Schema(description = "다른 어드민 API에 전달할 기수 식별자", requiredMode = Schema.RequiredMode.REQUIRED)
    val generationId: Long,
    @field:Schema(description = "기수 번호", requiredMode = Schema.RequiredMode.REQUIRED)
    val generationNumber: Int,
    @field:Schema(description = "기수 표시 이름", requiredMode = Schema.RequiredMode.REQUIRED)
    val generationName: String,
)

@RestController
@Tag(name = "Admin Generations", description = "운영진 기수 선택")
@SecurityRequirement(name = "staffBearerAuth")
class AdminGenerationListController(private val listGenerations: ListAdminGenerationsUseCase) {
    @Operation(
        summary = "관리 가능한 전체 기수 목록 조회",
        description = "STAFF는 별도 기수 소속 제한 없이 과거·현재·미래 전체 기수를 조회한다. 기수 번호·ID 내림차순이며 생성일 및 활동 여부로 제한하지 않는다. 페이지네이션 없이 반환하고, 등록된 기수가 없으면 빈 배열을 반환한다. 클라이언트는 첫 항목을 기본 기수로 선택할 수 있다.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "전체 기수 목록 조회 성공"),
        ApiResponse(responseCode = "401", description = "STAFF_AUTHENTICATION_FAILED"),
        ApiResponse(responseCode = "500", description = "GENERATION_QUERY_FAILED"),
    )
    @GetMapping("/api/admin/generations")
    fun list(): AdminGenerationListResponse = AdminGenerationListResponse(
        listGenerations.list().map { AdminGenerationListItemResponse(it.generationId.value, it.generationNumber, it.generationName) },
    )

    @ExceptionHandler(AdminGenerationQueryFailedException::class)
    fun queryFailed(): ResponseEntity<ErrorResponse> = ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(ErrorResponse(ApiErrorCode.GENERATION_QUERY_FAILED.name, "Generation query failed."))
}
