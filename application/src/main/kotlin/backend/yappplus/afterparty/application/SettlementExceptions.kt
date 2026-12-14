package backend.yappplus.afterparty.application

class SettlementNotFoundException : RuntimeException("Settlement was not found.")
class SettlementForbiddenException : RuntimeException("Settlement operation is forbidden.")
class SettlementVotingOpenException : RuntimeException("Settlement can start once afterparty voting closes.")
class SettlementRevisionConflictException : RuntimeException("Settlement revision is stale.")
class SettlementFinancialEditLockedException : RuntimeException("Financial fields are locked.")
class SettlementUnavailableException(cause: Throwable? = null) : RuntimeException("Settlement is temporarily unavailable.", cause)
