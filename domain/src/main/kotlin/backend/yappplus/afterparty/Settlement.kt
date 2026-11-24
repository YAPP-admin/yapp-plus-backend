package backend.yappplus.afterparty

import java.nio.charset.StandardCharsets
import java.time.Instant

/** Display labels are part of the OpenAPI contract; no external bank verification is performed. */
enum class SettlementBank(val label: String) {
    HANA("하나"), KB_KOOKMIN("KB국민"), IBK("기업"), NH("농협"), KYONGNAM("경남"), KWANGJU("광주"),
    BUSAN("부산"), KDB("산업"), SUHYUP("수협"), SHINHAN("신한"), WOORI("우리"), JEONBUK("전북"),
    JEJU("제주"), KAKAO("카카오뱅크"), K_BANK("케이뱅크"), TOSS("토스뱅크"), IM_BANK("아이엠뱅크(구 대구)"),
    SC_FIRST("SC제일"), CITI("한국씨티"), MG("새마을"), FORESTRY("산림조합"), CREDIT_UNION("신협"),
    POST_OFFICE("우체국"), SAVINGS("저축"),
}
enum class SettlementPaymentStatus { PAID, UNPAID }
data class SettlementAccount(val number: String, val holder: String) {
    init {
        require(number == number.trim() && number.length in 1..50 && number.matches(Regex("[0-9-]+")) && number.any(Char::isDigit))
        require(holder == holder.trim() && holder.isNotBlank() && holder.codePointCount(0, holder.length) in 1..100)
        require('\u0000' !in holder && StandardCharsets.UTF_8.newEncoder().canEncode(holder))
    }
    override fun toString(): String = "SettlementAccount(<redacted>)"
}
data class SettlementAmounts(val totalAmount: Long, val perPersonAmount: Long) {
    init { require(totalAmount > 0 && perPersonAmount > 0) { "Amounts must be positive integer KRW." } }
    fun receivable(debtorCount: Int): Long {
        require(debtorCount >= 0)
        return try { Math.multiplyExact(perPersonAmount, debtorCount.toLong()) }
        catch (e: ArithmeticException) { throw IllegalArgumentException("Receivable amount is out of range.") }
    }
}
object SettlementPolicy {
    fun nextReminder(now: Instant): Instant = now.plusSeconds(86_400)
    fun canEditFinancialFields(financialChanged: Boolean, paidCount: Int): Boolean = !financialChanged || paidCount == 0
}
