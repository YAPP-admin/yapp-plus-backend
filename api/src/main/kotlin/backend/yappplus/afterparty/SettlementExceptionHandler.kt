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

@RestControllerAdvice(assignableTypes=[SettlementController::class])
class SettlementExceptionHandler {
    @ExceptionHandler(IllegalArgumentException::class,DateTimeException::class,HttpMessageNotReadableException::class,MethodArgumentTypeMismatchException::class,MissingServletRequestParameterException::class)
    fun invalid()=error(400,ApiErrorCode.INVALID_SETTLEMENT_REQUEST,"정산 요청이 올바르지 않습니다.")
    @ExceptionHandler(SettlementNotFoundException::class) fun missing()=error(404,ApiErrorCode.SETTLEMENT_NOT_FOUND,"정산 또는 대상자를 찾을 수 없습니다.")
    @ExceptionHandler(SettlementForbiddenException::class) fun forbidden()=error(403,ApiErrorCode.SETTLEMENT_FORBIDDEN,"정산 작업 권한이 없습니다.")
    @ExceptionHandler(SettlementRevisionConflictException::class) fun stale()=error(409,ApiErrorCode.SETTLEMENT_REVISION_CONFLICT,"정산 정보가 변경되어 새로고침이 필요합니다.")
    @ExceptionHandler(SettlementFinancialEditLockedException::class) fun locked()=error(409,ApiErrorCode.SETTLEMENT_FINANCIAL_EDIT_LOCKED,"송금 완료 대상자가 있어 금융 정보를 변경할 수 없습니다.")
    @ExceptionHandler(SettlementVotingOpenException::class) fun votingOpen()=error(409,ApiErrorCode.SETTLEMENT_VOTING_OPEN,"뒤풀이 투표가 마감된 시각부터 정산할 수 있습니다.")
    @ExceptionHandler(SettlementUnavailableException::class) fun unavailable()=error(503,ApiErrorCode.SETTLEMENT_UNAVAILABLE,"정산 정보를 일시적으로 처리할 수 없습니다.")
    private fun error(status:Int,code:ApiErrorCode,message:String)=ResponseEntity.status(status).body(ErrorResponse(code.name,message))
}
