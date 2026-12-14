package backend.yappplus.afterparty.persistence

internal const val LIVE_SETTLEMENT_MEMBER =
    "u.deleted_at IS NULL AND ms.status<>'WITHDRAWN' AND m.review_status='APPROVED'"

internal val SETTLEMENT_WITH_ACTIVE_CREATOR = """
    FROM afterparty_settlements s
    JOIN users u ON u.id=s.creator_user_id
    JOIN memberships ms ON ms.id=s.creator_membership_id
    JOIN members m ON m.id=ms.member_id
    WHERE s.disabled_at IS NULL AND $LIVE_SETTLEMENT_MEMBER
""".trimIndent()

internal val SETTLEMENT_VISIBLE_TO_USER = """
    (s.creator_user_id=? OR EXISTS (
        SELECT 1 FROM afterparty_settlement_recipients sr
        JOIN users u ON u.id=sr.user_id
        JOIN memberships ms ON ms.id=sr.membership_id
        JOIN members m ON m.id=ms.member_id
        WHERE sr.settlement_id=s.id AND sr.user_id=? AND sr.removed_at IS NULL AND $LIVE_SETTLEMENT_MEMBER
    ))
""".trimIndent()
