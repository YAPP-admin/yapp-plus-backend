package backend.yappplus.afterparty

import backend.yappplus.afterparty.application.*
import backend.yappplus.auth.ApiErrorCode
import backend.yappplus.auth.ErrorResponse
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import java.time.DateTimeException

@RestControllerAdvice(assignableTypes = [AfterpartyController::class, AdminAfterpartyController::class])
class AfterpartyExceptionHandler {
    @ExceptionHandler(IllegalArgumentException::class, DateTimeException::class, HttpMessageNotReadableException::class,
        MissingServletRequestParameterException::class, MethodArgumentTypeMismatchException::class)
    fun invalid() = error(400, ApiErrorCode.INVALID_AFTERPARTY_REQUEST, "뒤풀이 요청이 올바르지 않습니다.")
    @ExceptionHandler(AfterpartyNotFoundException::class)
    fun notFound() = error(404, ApiErrorCode.AFTERPARTY_NOT_FOUND, "뒤풀이 또는 대상자를 찾을 수 없습니다.")
    @ExceptionHandler(AfterpartyGenerationNotFoundException::class)
    fun generationNotFound() = error(404, ApiErrorCode.GENERATION_NOT_FOUND, "기수를 찾을 수 없습니다.")
    @ExceptionHandler(AfterpartyResponseRequiredException::class)
    fun responseRequired() = error(403, ApiErrorCode.AFTERPARTY_RESPONSE_REQUIRED, "응답 후 참석자 명단을 조회할 수 있습니다.")
    @ExceptionHandler(AfterpartyVotingClosedException::class)
    fun closed() = error(409, ApiErrorCode.AFTERPARTY_VOTING_CLOSED, "뒤풀이 투표가 마감되었습니다.")
    @ExceptionHandler(AfterpartyEditClosedException::class)
    fun editClosed() = error(409, ApiErrorCode.AFTERPARTY_EDIT_CLOSED, "시작한 뒤풀이는 수정할 수 없습니다.")
    @ExceptionHandler(AfterpartyUnavailableException::class)
    fun unavailable() = error(503, ApiErrorCode.AFTERPARTY_UNAVAILABLE, "뒤풀이 정보를 일시적으로 처리할 수 없습니다.")
    private fun error(status: Int, code: ApiErrorCode, message: String) = ResponseEntity.status(status).body(ErrorResponse(code.name, message))
}
