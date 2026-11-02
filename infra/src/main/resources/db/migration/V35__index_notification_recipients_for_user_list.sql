CREATE INDEX ix_notification_recipients_user_created_id
    ON notification_recipients (user_id, created_at DESC, id DESC);
