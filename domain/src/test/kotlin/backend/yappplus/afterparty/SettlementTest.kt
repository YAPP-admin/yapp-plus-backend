package backend.yappplus.afterparty

import io.kotest.core.spec.style.FunSpec
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe

class SettlementTest:FunSpec({
    test("금액은 양의Long원문을 독립 보존하고 서로 다른 합계도 허용한다") {
        val a=SettlementAmounts(Long.MAX_VALUE,123)
        a.totalAmount shouldBe Long.MAX_VALUE
        a.receivable(3) shouldBe 369L
        SettlementAmounts(1,Long.MAX_VALUE).receivable(1) shouldBe Long.MAX_VALUE
        shouldThrow<IllegalArgumentException>{ SettlementAmounts(0,1) }
        shouldThrow<IllegalArgumentException>{ SettlementAmounts(1,-1) }
        shouldThrow<IllegalArgumentException>{ SettlementAmounts(1,Long.MAX_VALUE).receivable(2) }
    }
    test("은행24종과 계좌 앞자리0을 유지하며 출력에서 금융원문을 숨긴다") {
        SettlementBank.entries.size shouldBe 24
        val account=SettlementAccount("001-234","예금주")
        account.number shouldBe "001-234"
        account.toString().contains("001-234") shouldBe false
        account.toString().contains("예금주") shouldBe false
        shouldThrow<IllegalArgumentException>{ SettlementAccount("---","예금주") }
        shouldThrow<IllegalArgumentException>{ SettlementAccount("12abc","예금주") }
        shouldThrow<IllegalArgumentException>{ SettlementAccount("123","\uD800") }
    }
    test("현재납부자가 있는 금융수정만 막고 사진수정과 전원미납복귀는 허용한다") {
        SettlementPolicy.canEditFinancialFields(false,1) shouldBe true
        SettlementPolicy.canEditFinancialFields(true,0) shouldBe true
        SettlementPolicy.canEditFinancialFields(true,1) shouldBe false
    }
})
