package backend.yappplus.attendance.persistence

import backend.yappplus.attendance.AttendanceScorePolicyVersion
import backend.yappplus.attendance.StaffAttendanceDurationBand
import backend.yappplus.attendance.StaffAttendancePenaltyCategory
import backend.yappplus.attendance.StaffAttendanceSelection
import backend.yappplus.attendance.StaffAttendanceSelectionType
import backend.yappplus.attendance.StaffAttendanceOverride
import java.sql.ResultSet
import backend.yappplus.attendance.application.AttendancePersistenceException
import tools.jackson.databind.json.JsonMapper

/** A left-joined missing record has the original policy; unknown stored values fail closed. */
internal fun attendanceScorePolicyVersion(value: Int?): AttendanceScorePolicyVersion = when (value) {
    null, 1 -> AttendanceScorePolicyVersion.LEGACY
    2 -> AttendanceScorePolicyVersion.STAFF_SELECTED_STATUS
    3 -> AttendanceScorePolicyVersion.STAFF_EXPLICIT_SELECTION
    else -> throw AttendancePersistenceException(IllegalStateException("Unknown staff override score policy version."))
}


internal fun ResultSet.explicitStaffOverride(): StaffAttendanceOverride? {
    val rawJson = getString("staff_selected_selections")
    val selections = rawJson?.let(::decodeStaffSelectionsJson)
        ?: decodeStaffSelection(getString("staff_selected_statuses"))
    if (selections.isEmpty()) return null
    return StaffAttendanceOverride(
        selections,
        getTimestamp("staff_override_at").toInstant(),
    )
}

internal fun decodeStaffSelection(raw: String?): Set<StaffAttendanceSelection> =
    raw?.split(',')?.map { StaffAttendanceSelection.fromLegacyCode(it) }?.toSet().orEmpty()

internal fun decodeStaffSelectionsJson(raw: String): Set<StaffAttendanceSelection> = try {
    val root = selectionMapper.readTree(raw)
    require(root.isArray) { "Stored staff attendance selections must be an array." }
    root.iterator().asSequence().map { node ->
        require(node.isObject) { "Stored staff attendance selection must be an object." }
        StaffAttendanceSelection(
            type = StaffAttendanceSelectionType.valueOf(node.requiredText("type")),
            penaltyCategory = node.optionalText("penaltyCategory")?.let(StaffAttendancePenaltyCategory::valueOf),
            durationBand = node.optionalText("durationBand")?.let(StaffAttendanceDurationBand::valueOf),
            reason = node.optionalText("reason"),
        )
    }.toSet()
} catch (exception: RuntimeException) {
    throw AttendancePersistenceException(IllegalStateException("Stored staff attendance selections are invalid.", exception))
}

internal fun StaffAttendanceOverride.toStoredSelection(): String =
    selections.sortedWith(selectionComparator).joinToString(",") { it.legacyCode() }

internal fun StaffAttendanceOverride.toStoredSelectionsJson(): String =
    selectionMapper.writeValueAsString(selections.sortedWith(selectionComparator).map { selection ->
        mapOf(
            "type" to selection.type.name,
            "penaltyCategory" to selection.penaltyCategory?.name,
            "durationBand" to selection.durationBand?.name,
            "reason" to selection.reason,
        )
    })

internal fun Iterable<StaffAttendanceSelection>.sortedForStorage(): List<StaffAttendanceSelection> =
    sortedWith(selectionComparator)

private fun tools.jackson.databind.JsonNode.requiredText(field: String): String {
    val value = this[field]
    require(value != null && value.isString) { "Stored staff attendance selection field $field must be a string." }
    return value.stringValue()
}

private fun tools.jackson.databind.JsonNode.optionalText(field: String): String? {
    val value = this[field] ?: return null
    if (value.isNull) return null
    require(value.isString) { "Stored staff attendance selection field $field must be a string or null." }
    return value.stringValue()
}

private val selectionComparator = compareBy<StaffAttendanceSelection> { it.type.ordinal }
    .thenBy { it.penaltyCategory?.ordinal ?: -1 }
    .thenBy { it.durationBand?.ordinal ?: -1 }

private val selectionMapper = JsonMapper.builder().build()
