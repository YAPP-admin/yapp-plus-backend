package backend.yappplus.post

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.post.application.InvalidCursorException
import backend.yappplus.post.application.UserPostListItemView
import backend.yappplus.post.application.UserPostService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

data class UserPostListItemResponse(
    val postId: Long,
    @field:Schema(allowableValues = ["SESSION", "ASSIGNMENT", "OPERATION"])
    val type: String,
    val title: String,
    val createdDate: LocalDate,
    @field:Schema(nullable = true, description = "과제 마감일까지 남은 서울 날짜 기준 일수. 지난 과제는 음수이며 다른 유형은 null")
    val daysUntilDeadline: Long?,
)

data class UserPostListResponse(
    val totalPostCount: Long,
    val items: List<UserPostListItemResponse>,
    val nextCursor: String?,
)

@RestController
@RequestMapping("/api/posts")
@Tag(name = "User Posts", description = "사용자 공지 조회")
@SecurityRequirement(name = "userBearerAuth")
internal class UserPostController(private val service: UserPostService) {
    @GetMapping
    @Operation(summary = "열람 가능한 공지 목록 조회", description = "전체 기수에서 현재 열람 가능한 글을 게시 시각과 ID 역순으로 20개씩 조회한다. 권한이 변하면 첫 페이지부터 다시 조회한다.")
    @ApiResponses(ApiResponse(responseCode = "200"), ApiResponse(responseCode = "400"), ApiResponse(responseCode = "401"))
    fun list(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(description = "공지 유형 필터", schema = Schema(allowableValues = ["ALL", "SESSION", "ASSIGNMENT", "OPERATION"]))
        @RequestParam(defaultValue = "ALL") type: String,
        @RequestParam(required = false) cursor: String?,
    ): UserPostListResponse = service.findList(userId, type, cursor).let { result ->
        UserPostListResponse(result.totalPostCount, result.items.map(UserPostListItemView::toResponse), result.nextCursor)
    }

    @ExceptionHandler(InvalidCursorException::class)
    fun invalidCursor(exception: InvalidCursorException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_CURSOR", exception.message))

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalidRequest(exception: IllegalArgumentException) = ResponseEntity.badRequest().body(ErrorResponse("INVALID_POST_REQUEST", exception.message))
}

private fun UserPostListItemView.toResponse() =
    UserPostListItemResponse(postId, type, title, createdDate, daysUntilDeadline)
