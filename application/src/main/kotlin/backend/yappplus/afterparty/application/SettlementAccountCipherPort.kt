package backend.yappplus.afterparty.application

import backend.yappplus.afterparty.SettlementAccount

data class SettlementAccountScope(val ownerUserId: Long, val afterpartyId: Long)

interface SettlementAccountCipherPort {
    fun encrypt(account: SettlementAccount, scope: SettlementAccountScope): ByteArray
    fun decrypt(encrypted: ByteArray, scope: SettlementAccountScope): SettlementAccount
}
