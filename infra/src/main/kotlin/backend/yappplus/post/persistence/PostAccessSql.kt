package backend.yappplus.post.persistence

/** Shared SQL predicate for current entitlement; publication snapshots remain audit data. */
internal object PostAccessSql {
    fun activeUser(user: String): String =
        "EXISTS (SELECT 1 FROM users active_user WHERE active_user.id = $user AND active_user.deleted_at IS NULL)"

    fun notWithdrawn(user: String): String = """(
        NOT EXISTS (SELECT 1 FROM memberships withdrawal WHERE withdrawal.user_id = $user)
        OR EXISTS (SELECT 1 FROM memberships active WHERE active.user_id = $user AND active.status <> 'WITHDRAWN')
    )""".trimIndent()

    fun approved(user: String): String =
        "EXISTS (SELECT 1 FROM members approved_member WHERE approved_member.user_id = $user AND approved_member.review_status = 'APPROVED')"

    fun visible(post: String, user: String): String = """(
        $post.deleted_at IS NULL AND ${activeUser(user)} AND ${notWithdrawn(user)} AND (
            ($post.audience_kind = 'GROUP' AND $post.audience_group = 'ALL_USERS' AND ${approved(user)})
            OR (($post.audience_kind <> 'GROUP' OR $post.audience_group <> 'ALL_USERS') AND
                EXISTS (SELECT 1 FROM post_recipients visible_recipient
                    WHERE visible_recipient.post_id = $post.id AND visible_recipient.user_id = $user))
        )
    )""".trimIndent()

    fun allUsersRecipient(user: String): String = "(${activeUser(user)} AND ${approved(user)} AND ${notWithdrawn(user)})"
}
