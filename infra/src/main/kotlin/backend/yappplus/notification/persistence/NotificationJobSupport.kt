package backend.yappplus.notification.persistence

import backend.yappplus.notification.NotificationTargetRole
import backend.yappplus.notification.SessionReminderKind
import backend.yappplus.notification.application.NotificationNavigationTarget
import backend.yappplus.user.Position

/** A worker must leave newer contracts untouched while application versions overlap. */
internal object NotificationJobSupport {
    private fun values(names: List<String>) = names.joinToString(",") { "'$it'" }
    fun sql(alias: String = "notification_jobs"): String {
        require(alias.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
        return """(
            $alias.target_role IN (${values(NotificationTargetRole.entries.map { it.name })})
            AND ($alias.target_position IS NULL OR $alias.target_position IN (${values(Position.entries.map { it.name })}))
            AND ($alias.navigation_target IS NULL OR $alias.navigation_target IN (${values(NotificationNavigationTarget.entries.map { it.name })}))
            AND (
                ($alias.source='GENERAL' AND $alias.reminder_kind IS NULL AND $alias.settlement_kind IS NULL)
                OR ($alias.source='SESSION_REMINDER' AND $alias.target_role='PLAYER' AND $alias.target_position IS NULL AND $alias.reminder_kind IN (${values(SessionReminderKind.entries.map { it.name })}) AND $alias.settlement_kind IS NULL)
                OR ($alias.source='TEAM_PHOTO_APPROVAL' AND $alias.target_role='PLAYER' AND $alias.target_position IS NULL AND $alias.reminder_kind IS NULL AND $alias.settlement_kind IS NULL)
                OR ($alias.source='IMPROMPTU_SCHEDULE' AND $alias.target_role='ALL_USERS' AND $alias.target_position IS NULL AND $alias.reminder_kind IS NULL AND $alias.settlement_kind IS NULL AND $alias.navigation_target='IMPROMPTU_DETAIL')
                OR ($alias.source='SETTLEMENT' AND $alias.target_role='ALL_USERS' AND $alias.target_position IS NULL AND $alias.settlement_kind IN ('CREATED','REMINDER') AND $alias.reminder_kind IS NULL)
            )
        )""".trimIndent()
    }
}
