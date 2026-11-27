package backend.yappplus.session.persistence

import backend.yappplus.session.application.SessionTransactionRunner
import org.springframework.stereotype.Component
import org.springframework.transaction.TransactionException
import org.springframework.transaction.support.TransactionTemplate
import backend.yappplus.session.application.SessionPersistenceException

@Component
internal class SpringSessionTransactionRunner(
    private val transactionTemplate: TransactionTemplate,
) : SessionTransactionRunner {
    override fun <T : Any> required(block: () -> T): T = try {
        transactionTemplate.execute { block() }!!
    } catch (exception: TransactionException) {
        throw SessionPersistenceException(exception)
    }
}
