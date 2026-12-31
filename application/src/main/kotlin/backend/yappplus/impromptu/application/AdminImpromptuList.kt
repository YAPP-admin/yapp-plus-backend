package backend.yappplus.impromptu.application

import backend.yappplus.user.Position
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

enum class AdminImpromptuTab { ONGOING, PAST, HIDDEN }

data class AdminImpromptuKey(val date: LocalDate, val time: LocalTime?, val id: Long)

data class AdminImpromptuHost(val id: Long, val name: String?, val generation: Int?, val position: Position?)

data class AdminImpromptuRow(
    val key: AdminImpromptuKey,
    val title: String,
    val closed: Boolean,
    val host: AdminImpromptuHost,
    val participantCount: Int,
    val capacity: Int,
)

interface AdminImpromptuListPort {
    fun listAdmin(tab: AdminImpromptuTab, asOf: Instant, after: AdminImpromptuKey?, limit: Int): List<AdminImpromptuRow>
}

data class AdminImpromptuPage(val items: List<AdminImpromptuRow>, val nextKey: AdminImpromptuKey?)

class AdminImpromptuList(private val port: AdminImpromptuListPort) {
    fun list(tab: AdminImpromptuTab, asOf: Instant, after: AdminImpromptuKey?, size: Int): AdminImpromptuPage {
        val rows = port.listAdmin(tab, asOf, after, size + 1)
        return AdminImpromptuPage(rows.take(size), rows.getOrNull(size)?.let { rows[size - 1].key })
    }
}
