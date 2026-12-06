package backend.yappplus.migration

internal data class ExpectedDevFk(
    val childTable: String,
    val name: String,
    val definition: String,
    val deleteAction: String,
)

// Mirrors the reviewed post-V51 definitions in R__dev_test_user_personal_cascade.devsql.
internal val expectedDevPersonalFks: List<ExpectedDevFk> = listOf(
    ExpectedDevFk("afterparty_response_histories", "afterparty_response_histories_recipient_id_fkey", "FOREIGN KEY (recipient_id) REFERENCES afterparty_recipients(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_event_log", "fk_attendance_events_history", "FOREIGN KEY (attendance_history_id, attendance_record_id, generation_id) REFERENCES attendance_record_histories(id, attendance_record_id, generation_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_record_history_incidents", "fk_attendance_record_history_incidents_history", "FOREIGN KEY (attendance_record_history_id) REFERENCES attendance_record_histories(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_event_log", "fk_attendance_events_record", "FOREIGN KEY (attendance_record_id, generation_id, session_id, membership_id) REFERENCES attendance_records(id, generation_id, session_id, membership_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_incidents", "fk_attendance_incidents_record", "FOREIGN KEY (attendance_record_id) REFERENCES attendance_records(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_record_histories", "fk_attendance_record_histories_record", "FOREIGN KEY (attendance_record_id, generation_id) REFERENCES attendance_records(id, generation_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_event_log", "fk_attendance_events_report", "FOREIGN KEY (report_submission_id, generation_id, session_id, membership_id) REFERENCES attendance_report_submissions(id, generation_id, session_id, membership_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("notification_device_registrations", "notification_device_registrations_session_id_fkey", "FOREIGN KEY (session_id) REFERENCES auth_sessions(session_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("member_review_histories", "fk_member_review_histories_member", "FOREIGN KEY (member_id) REFERENCES members(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("memberships", "fk_memberships_member", "FOREIGN KEY (member_id) REFERENCES members(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("afterparty_recipients", "afterparty_recipients_membership_id_user_id_generation_id_fkey", "FOREIGN KEY (membership_id, user_id, generation_id) REFERENCES memberships(id, user_id, generation_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_event_log", "fk_attendance_events_membership", "FOREIGN KEY (membership_id, generation_id) REFERENCES memberships(id, generation_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_records", "fk_attendance_records_membership", "FOREIGN KEY (membership_id, generation_id) REFERENCES memberships(id, generation_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("attendance_report_submissions", "attendance_report_submissions_membership_id_fkey", "FOREIGN KEY (membership_id) REFERENCES memberships(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("membership_admin_changes", "membership_admin_changes_membership_id_fkey", "FOREIGN KEY (membership_id) REFERENCES memberships(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("membership_applications", "fk_membership_applications_approved_membership", "FOREIGN KEY (approved_membership_id, user_id, generation_id) REFERENCES memberships(id, user_id, generation_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("membership_status_histories", "fk_membership_status_histories_membership", "FOREIGN KEY (membership_id) REFERENCES memberships(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("notification_delivery_attempts", "notification_delivery_attempts_delivery_id_fkey", "FOREIGN KEY (delivery_id) REFERENCES notification_deliveries(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("notification_deliveries", "notification_deliveries_recipient_id_fkey", "FOREIGN KEY (recipient_id) REFERENCES notification_recipients(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("post_push_delivery_attempts", "post_push_delivery_attempts_delivery_id_fkey", "FOREIGN KEY (delivery_id) REFERENCES post_push_deliveries(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("post_push_deliveries", "post_push_deliveries_job_id_user_id_fkey", "FOREIGN KEY (job_id, user_id) REFERENCES post_push_recipients(job_id, user_id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("audience_user_targets", "fk_audience_user_targets_user", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("auth_sessions", "auth_sessions_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("members", "fk_members_user", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("membership_applications", "fk_membership_applications_user", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("memberships", "fk_memberships_user", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("notification_device_registrations", "notification_device_registrations_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("notification_recipients", "notification_recipients_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("post_acknowledgements", "fk_post_acknowledgements_user", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("post_push_recipients", "post_push_recipients_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("post_recipients", "fk_post_recipients_user", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
    ExpectedDevFk("user_admin_name_changes", "user_admin_name_changes_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE", "c"),
)

internal val expectedDevProtectedFks: List<ExpectedDevFk> = listOf(
    ExpectedDevFk("afterparty_settlement_recipients", "afterparty_settlement_recipie_afterparty_recipient_id_afte_fkey", "FOREIGN KEY (afterparty_recipient_id, afterparty_id, user_id, membership_id) REFERENCES afterparty_recipients(id, afterparty_id, user_id, membership_id)", "a"),
    ExpectedDevFk("afterparty_settlements", "afterparty_settlements_creator_recipient_id_afterparty_id__fkey", "FOREIGN KEY (creator_recipient_id, afterparty_id, creator_user_id, creator_membership_id) REFERENCES afterparty_recipients(id, afterparty_id, user_id, membership_id)", "a"),
    ExpectedDevFk("team_attendance_photo_members", "team_attendance_photo_members_membership_id_fkey", "FOREIGN KEY (membership_id) REFERENCES memberships(id)", "a"),
    ExpectedDevFk("team_attendance_photo_uploads", "team_attendance_photo_uploads_uploader_membership_id_fkey", "FOREIGN KEY (uploader_membership_id) REFERENCES memberships(id)", "a"),
    ExpectedDevFk("team_attendance_photos", "team_attendance_photos_uploader_membership_id_fkey", "FOREIGN KEY (uploader_membership_id) REFERENCES memberships(id)", "a"),
    ExpectedDevFk("afterparty_settlement_change_histories", "afterparty_settlement_change_histories_actor_user_id_fkey", "FOREIGN KEY (actor_user_id) REFERENCES users(id)", "a"),
    ExpectedDevFk("afterparty_settlement_payment_histories", "afterparty_settlement_payment_histories_actor_user_id_fkey", "FOREIGN KEY (actor_user_id) REFERENCES users(id)", "a"),
    ExpectedDevFk("settlement_image_uploads", "settlement_image_uploads_owner_user_id_fkey", "FOREIGN KEY (owner_user_id) REFERENCES users(id)", "a"),
    ExpectedDevFk("attendance_event_log", "fk_attendance_events_photo_member", "FOREIGN KEY (photo_id, membership_id) REFERENCES team_attendance_photo_members(photo_id, membership_id) ON DELETE RESTRICT", "r"),
    ExpectedDevFk("attendance_event_log", "fk_attendance_events_photo", "FOREIGN KEY (photo_id, generation_id, session_id) REFERENCES team_attendance_photos(id, generation_id, session_id) ON DELETE RESTRICT", "r"),
    ExpectedDevFk("apple_credentials", "apple_credentials_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL", "n"),
    ExpectedDevFk("apple_identity_states", "apple_identity_states_user_id_fkey", "FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL", "n"),
)
