package backend.yappplus.gathering

import backend.yappplus.auth.AUTHENTICATED_USER_ID_ATTRIBUTE
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import backend.yappplus.gathering.application.GatheringActivityPostNotFoundException
import backend.yappplus.gathering.application.GatheringPersistenceException
import backend.yappplus.gathering.application.GatheringPhotoUnavailableException
import backend.yappplus.gathering.application.GatheringPhotoUpload
import backend.yappplus.gathering.application.GatheringPhotoUploadSpec
import backend.yappplus.gathering.application.GatheringPostEditClosedException
import backend.yappplus.gathering.application.GatheringPostEditForbiddenException
import backend.yappplus.gathering.application.GatheringPostEdits
import backend.yappplus.gathering.application.GatheringPostEditTarget
import backend.yappplus.gathering.application.GatheringPostFutureWeekException
import backend.yappplus.gathering.application.InvalidGatheringPhotoUploadException
import backend.yappplus.gathering.application.InvalidGatheringPostEditException
import backend.yappplus.user.UserId
import backend.yappplus.user.application.MemberApprovalCheckUnavailableException
import backend.yappplus.user.application.MemberApprovalRequiredException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.Instant

internal data class GatheringPostEditRequest(
    @field:Schema(minimum = "1", maximum = "14", description = "현재 또는 지난 활동 주차", requiredMode = Schema.RequiredMode.REQUIRED)
    val weekNumber: Int,
    @field:Schema(description = "최종 본문. 확장 자소 클러스터 기준 500자 이하. null 또는 생략하면 본문을 지운다.", nullable = true)
    val body: String?,
    @field:ArraySchema(
        arraySchema = Schema(description = "최종 사진 순서. 첫 참조가 대표 사진이다.", requiredMode = Schema.RequiredMode.REQUIRED),
        schema = Schema(type = "string", minLength = 1),
        minItems = 1,
        maxItems = 10,
    )
    val photoReferences: List<String?>,
)

internal data class GatheringPhotoReservationRequest(
    @field:Schema(allowableValues = ["image/jpeg", "image/png"], requiredMode = Schema.RequiredMode.REQUIRED)
    val contentType: String,
    @field:Schema(minimum = "1", maximum = "10485760", requiredMode = Schema.RequiredMode.REQUIRED)
    val sizeBytes: Long,
    @field:Schema(description = "파일의 SHA-256 다이제스트를 표준 Base64로 인코딩한 값", minLength = 44, maxLength = 44,
        requiredMode = Schema.RequiredMode.REQUIRED)
    val checksumSha256: String,
)

internal data class GatheringPhotoReservationResponse(
    @field:Schema(description = "수정 요청에 사용하는 사진 참조", requiredMode = Schema.RequiredMode.REQUIRED)
    val reference: String,
    @field:Schema(description = "파일을 PUT할 서명 URL", requiredMode = Schema.RequiredMode.REQUIRED)
    val uploadUrl: String,
    @field:Schema(description = "파일 PUT에 필요한 서명된 헤더", requiredMode = Schema.RequiredMode.REQUIRED)
    val uploadHeaders: Map<String, String>,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val uploadExpiresAt: Instant,
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    val reservationExpiresAt: Instant,
)

@RestController
@RequestMapping("/api/gatherings/{gatheringId}/posts/{postId}")
@Tag(name = "User Gathering")
@SecurityRequirement(name = "userBearerAuth")
internal class GatheringPostEditController(private val edits: GatheringPostEdits) {
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "소모임 활동 인증 글 수정", description = "COM-03·MEM-05. 활동 중인 소모임에 현재 참여하는 작성자가 글의 주차·본문·사진 순서를 수정한다.")
    @ApiResponses(
        ApiResponse(responseCode = "204", description = "수정 완료", content = [Content()]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST 또는 INVALID_GATHERING_PHOTO_UPLOAD", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 GATHERING_POST_EDIT_FORBIDDEN", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_POST_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_POST_EDIT_CLOSED 또는 GATHERING_POST_FUTURE_WEEK", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE, MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun edit(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable gatheringId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable postId: Long,
        @RequestBody request: GatheringPostEditRequest,
    ) {
        val target = target(gatheringId, postId, userId)
        val references = request.photoReferences.map { it ?: throw InvalidGatheringPostEditException() }
        edits.edit(target, request.weekNumber, request.body, references)
    }

    @PostMapping("/photo-uploads")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "소모임 인증 글 수정 사진 업로드 예약", description = "COM-03·MEM-05. 수정 대상 글에서 사용할 JPEG·PNG 한 장의 업로드를 예약한다. 파일 PUT 뒤 인증 글 수정 요청에서 업로드를 검증한다.")
    @ApiResponses(
        ApiResponse(responseCode = "201", description = "예약 완료", content = [Content(schema = Schema(implementation = GatheringPhotoReservationResponse::class))]),
        ApiResponse(responseCode = "400", description = "INVALID_GATHERING_REQUEST", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "401", description = "AUTHENTICATION_FAILED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "403", description = "MEMBER_APPROVAL_REQUIRED 또는 GATHERING_POST_EDIT_FORBIDDEN", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "404", description = "GATHERING_POST_NOT_FOUND", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "409", description = "GATHERING_POST_EDIT_CLOSED", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
        ApiResponse(responseCode = "415", description = "지원하지 않는 요청 Content-Type", content = [Content()]),
        ApiResponse(responseCode = "503", description = "GATHERING_UNAVAILABLE, MEMBER_APPROVAL_CHECK_UNAVAILABLE 또는 GATHERING_PHOTO_UNAVAILABLE", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    )
    fun reservePhoto(
        @RequestAttribute(AUTHENTICATED_USER_ID_ATTRIBUTE) userId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable gatheringId: Long,
        @Parameter(schema = Schema(minimum = "1")) @PathVariable postId: Long,
        @RequestBody request: GatheringPhotoReservationRequest,
    ): GatheringPhotoReservationResponse {
        val target = target(gatheringId, postId, userId)
        val spec = GatheringPhotoUploadSpec(request.contentType, request.sizeBytes, request.checksumSha256)
        return edits.reservePhoto(target, spec).toResponse()
    }

    @ExceptionHandler(InvalidGatheringPostEditException::class, HttpMessageNotReadableException::class, MethodArgumentTypeMismatchException::class)
    fun invalidRequest() = error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_REQUEST, "Invalid gathering request.")

    @ExceptionHandler(InvalidGatheringPhotoUploadException::class)
    fun invalidUpload(exception: InvalidGatheringPhotoUploadException) =
        error(HttpStatus.BAD_REQUEST, ApiErrorCode.INVALID_GATHERING_PHOTO_UPLOAD, exception.message)

    @ExceptionHandler(MemberApprovalRequiredException::class)
    fun approvalRequired(exception: MemberApprovalRequiredException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.MEMBER_APPROVAL_REQUIRED, exception.message)

    @ExceptionHandler(GatheringPostEditForbiddenException::class)
    fun forbidden(exception: GatheringPostEditForbiddenException) =
        error(HttpStatus.FORBIDDEN, ApiErrorCode.GATHERING_POST_EDIT_FORBIDDEN, exception.message)

    @ExceptionHandler(GatheringActivityPostNotFoundException::class)
    fun notFound(exception: GatheringActivityPostNotFoundException) =
        error(HttpStatus.NOT_FOUND, ApiErrorCode.GATHERING_POST_NOT_FOUND, exception.message)

    @ExceptionHandler(GatheringPostEditClosedException::class)
    fun closed(exception: GatheringPostEditClosedException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_POST_EDIT_CLOSED, exception.message)

    @ExceptionHandler(GatheringPostFutureWeekException::class)
    fun futureWeek(exception: GatheringPostFutureWeekException) =
        error(HttpStatus.CONFLICT, ApiErrorCode.GATHERING_POST_FUTURE_WEEK, exception.message)

    @ExceptionHandler(MemberApprovalCheckUnavailableException::class)
    fun approvalUnavailable(exception: MemberApprovalCheckUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.MEMBER_APPROVAL_CHECK_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPersistenceException::class)
    fun unavailable(exception: GatheringPersistenceException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_UNAVAILABLE, exception.message)

    @ExceptionHandler(GatheringPhotoUnavailableException::class)
    fun photoUnavailable(exception: GatheringPhotoUnavailableException) =
        error(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.GATHERING_PHOTO_UNAVAILABLE, exception.message)

    private fun target(gatheringId: Long, postId: Long, userId: Long): GatheringPostEditTarget {
        if (gatheringId <= 0 || postId <= 0) throw InvalidGatheringPostEditException()
        return GatheringPostEditTarget(gatheringId, postId, UserId(userId))
    }

    private fun error(status: HttpStatus, code: ApiErrorCode, message: String?) =
        ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}

private fun GatheringPhotoUpload.toResponse() =
    GatheringPhotoReservationResponse(reference, uploadUrl, uploadHeaders, uploadExpiresAt, reservationExpiresAt)
