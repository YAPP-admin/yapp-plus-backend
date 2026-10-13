package backend.yappplus.attendance.application.port

interface TransactionRunner {
    fun <T : Any> required(block: () -> T): T
}
