INSERT INTO post_recipients (
    post_id, user_id, name_at_publish, generation_number_at_publish, position_at_publish
)
SELECT p.id, u.id, u.name, g.number, m.position
FROM posts p
JOIN generations g ON g.id = p.generation_id
JOIN memberships m ON m.generation_id = p.generation_id AND m.status = 'STAFF'
JOIN users u ON u.id = m.user_id AND u.deleted_at IS NULL
JOIN members member ON member.user_id = u.id AND member.review_status = 'APPROVED'
WHERE p.category_code = 'ASSIGNMENT' AND p.audience_kind = 'POSITIONS' AND p.deleted_at IS NULL
ON CONFLICT (post_id, user_id) DO NOTHING;
