package backend.yappplus.auth

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema

/** Public error codes returned by API exception handlers and authentication filters. */
enum class ApiErrorCode {
    ACTIVE_GENERATION_CONFLICT,
    ATTENDANCE_CODE_CONFLICT,
    ATTENDANCE_CODE_NOT_ISSUED,
    ATTENDANCE_CODE_UPDATE_FAILED,
    ATTENDANCE_REPORT_NOT_ELIGIBLE,
    ATTENDANCE_REPORT_SESSION_CONFLICT,
    ATTENDANCE_REPORT_SESSION_CHANGED,
    ATTENDANCE_REPORT_UNAVAILABLE,
    ATTENDANCE_SCORE_NOT_ELIGIBLE,
    ATTENDANCE_SCORE_INCONSISTENT,
    ATTENDANCE_SESSION_NOT_FOUND,
    ATTENDANCE_UNAVAILABLE,
    TEAM_ATTENDANCE_PENDING,
    AUTHENTICATION_FAILED,
    AUTHENTICATION_STATE_INVALID,
    CURRENT_GENERATION_NOT_FOUND,
    CURRENT_WEEK_SESSION_CONFLICT,
    EMPTY_POST_AUDIENCE,
    GENERATION_NOT_FOUND,
    INVALID_ATTENDANCE_CODE,
    INVALID_ATTENDANCE_HISTORY_CURSOR,
    INVALID_ATTENDANCE_REPORT,
    INVALID_ATTENDANCE_REQUEST,
    INVALID_HISTORY_REQUEST,
    INVALID_MEMBER_REQUEST,
    INVALID_MEMBER_CURSOR,
    INVALID_POST_CURSOR,
    INVALID_POST_IMAGE,
    INVALID_POST_REQUEST,
    INVALID_REQUEST,
    INVALID_SESSION_REQUEST,
    INVALID_STAFF_AUTHENTICATION_REQUEST,
    INVALID_TEAM_REQUEST,
    MEMBER_CONFLICT,
    MEMBER_NOT_FOUND,
    MEMBER_DATA_UNAVAILABLE,
    MEMBER_UPDATE_CONFLICT,
    MEMBER_UPDATE_INELIGIBLE,
    POST_IDEMPOTENCY_CONFLICT,
    POST_IMAGE_CONFLICT,
    POST_IMAGE_STORAGE_FAILED,
    POST_NOT_FOUND,
    RETAINED_HISTORY_UNAVAILABLE,
    ROSTER_CONFLICT,
    ROSTER_PERSISTENCE_FAILED,
    ROSTER_VALIDATION_FAILED,
    SESSION_DATE_CONFLICT,
    SESSION_DELETE_CONFLICT,
    SESSION_MANAGEMENT_DISABLED,
    SESSION_NOT_FOUND,
    SESSION_UPDATE_CONFLICT,
    STAFF_AUTHENTICATION_FAILED,
    TEAM_ASSIGNMENT_STALE,
    TEAM_CONFLICT,
    TEAM_MEMBER_INELIGIBLE,
    TEAM_MEMBER_NOT_FOUND,
    TEAM_NAME_CONFLICT,
    TEAM_NOT_FOUND,
    TEAM_PHOTO_INVALID,
    TEAM_PHOTO_NOT_ELIGIBLE,
    TEAM_PHOTO_NOT_FOUND,
    TEAM_PHOTO_STORAGE_FAILED,
    TEAM_PHOTO_UNAVAILABLE,
    TEAM_VERSION_CONFLICT,
    USER_ALREADY_EXISTS,
    USER_NOT_FOUND,
    USER_REGISTRATION_FAILED,
    USER_WITHDRAWAL_FAILED,
}

enum class RegistrationFieldErrorCode {
    REQUIRED,
    INVALID_FORMAT,
    TOO_LONG,
    ALREADY_EXISTS,
}

data class RegistrationFieldError(
    @field:Schema(description = "가입 요청 필드", allowableValues = ["name", "phoneNumber"])
    val field: String,
    @field:Schema(description = "필드별 기계 판독 오류 코드")
    val code: RegistrationFieldErrorCode,
    @field:Schema(description = "사용자에게 표시할 수 있는 오류 설명")
    val message: String,
)

data class ErrorResponse(
    @field:Schema(description = "기계 판독용 오류 코드", example = "AUTHENTICATION_FAILED")
    val code: String,
    @field:Schema(description = "오류 설명. 클라이언트 분기는 code를 사용한다.", nullable = true)
    val message: String?,
    @get:JsonInclude(JsonInclude.Include.NON_EMPTY)
    @field:Schema(description = "회원가입 요청의 필드별 오류. 값이 없으면 응답 JSON에서 생략된다.", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val fieldErrors: List<RegistrationFieldError> = emptyList(),
)
