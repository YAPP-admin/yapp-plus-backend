package backend.yappplus.transaction

import backend.yappplus.attendance.application.AttendancePersistenceException
import backend.yappplus.attendance.application.port.TransactionRunner
import org.springframework.context.annotation.Profile
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate

@Component
@Profile("db")
internal class SpringTransactionRunner(
    private val transactionTemplate: TransactionTemplate,
) : TransactionRunner {
    override fun <T : Any> required(block: () -> T): T = try {
        transactionTemplate.execute { block() }
    } catch (exception: DataAccessException) {
        throw AttendancePersistenceException(exception)
    } catch (exception: TransactionException) {
        throw AttendancePersistenceException(exception)
    }
}
