package backend.yappplus.user.persistence

import backend.yappplus.attendance.persistence.AttendanceIncidentJpaEntity
import backend.yappplus.attendance.persistence.AttendanceRecordHistoryIncidentJpaEntity
import backend.yappplus.attendance.persistence.AttendanceRecordHistoryJpaEntity
import backend.yappplus.attendance.persistence.AttendanceRecordJpaEntity
import backend.yappplus.attendance.persistence.SessionAttendanceCodeStateJpaEntity
import backend.yappplus.post.persistence.AssignmentPostDetailJpaEntity
import backend.yappplus.post.persistence.AudienceRoleTargetJpaEntity
import backend.yappplus.post.persistence.AudienceSetJpaEntity
import backend.yappplus.post.persistence.AudienceUserTargetJpaEntity
import backend.yappplus.post.persistence.PostAcknowledgementJpaEntity
import backend.yappplus.post.persistence.PostCategoryJpaEntity
import backend.yappplus.post.persistence.PostImageJpaEntity
import backend.yappplus.post.persistence.PostJpaEntity
import backend.yappplus.session.persistence.SessionJpaEntity
import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import com.navercorp.fixturemonkey.kotlin.setExp
import com.zaxxer.hikari.HikariDataSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.shouldBe
import org.postgresql.PGConnection
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource
import jakarta.persistence.EntityManagerFactory

@SpringBootTest(
    classes = [PersistenceSchemaIntegrationTest.TestApplication::class],
    properties = [
        "spring.config.import=classpath:application-db.yml",
    ],
)
@Transactional
@ApplyExtension(SpringExtension::class)
class PersistenceSchemaIntegrationTest @Autowired constructor(
    private val dataSource: DataSource,
    private val entityManagerFactory: EntityManagerFactory,
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    val fixtureMonkey = FixtureMonkey.builder()
        .plugin(KotlinPlugin())
        .build()

    given("1차 코드 참조 제거 후 JPA 검증 컨텍스트") {
        then("구형 네 테이블은 유지하지만 ORM 엔티티로 관리하지 않는다") {
            val entities = entityManagerFactory.metamodel.entities.map { it.javaType.simpleName }.toSet()
            ("AttendanceRecordJpaEntity" in entities) shouldBe true
            listOf("AttendanceReportJpaEntity", "AttendanceReportItemJpaEntity", "AttendanceReportHistoryJpaEntity", "AttendanceReportHistoryItemJpaEntity").forEach {
                (it in entities) shouldBe false
            }
            jdbcTemplate.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN ('attendance_reports','attendance_report_items','attendance_report_histories','attendance_report_history_items')", Long::class.java) shouldBe 4L
        }
    }

    given("Flyway가 적용된 PostgreSQL") {
        `when`("JPA가 사용하는 테이블을 조회하면") {
            then("모든 테이블이 생성되어 있다") {
                val tableCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.tables
                    WHERE table_schema = 'public'
                      AND table_name IN (
                          'users',
                          'generations',
                          'memberships',
                          'membership_status_histories',
                          'membership_admin_changes',
                          'sessions',
                          'attendance_records',
                          'attendance_incidents',
                          'attendance_record_histories',
                          'attendance_record_history_incidents',
                          'attendance_reports',
                          'attendance_report_items',
                          'attendance_report_histories',
                          'attendance_report_history_items',
                          'post_categories',
                          'audience_sets',
                          'audience_role_targets',
                          'audience_user_targets',
                          'posts',
                          'assignment_post_details',
                          'post_images',
                          'post_acknowledgements',
                          'post_audience_positions',
                          'post_recipients',
                          'post_image_uploads',
                          'post_creation_requests',
                          'generation_roster_entries',
                          'membership_applications',
                          'session_attendance_code_states',
                          'staff',
                          'staff_sessions'
                          ,'teams'
                      )
                    """.trimIndent(),
                    Int::class.java,
                )

                tableCount shouldBe 32
            }
        }

        `when`("Generation 물리 스키마의 식별자를 조회하면") {
            then("현재 schema의 테이블·컬럼·제약·인덱스·함수에 cohort가 남지 않는다") {
                val oldTableCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.tables
                    WHERE table_schema = 'public'
                      AND table_name IN ('cohorts', 'cohort_roster_entries')
                    """.trimIndent(),
                    Int::class.java,
                )
                val oldColumnCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.columns
                    WHERE table_schema = 'public' AND column_name ILIKE '%cohort%'
                    """.trimIndent(),
                    Int::class.java,
                )
                val oldConstraintCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM pg_constraint WHERE connamespace = 'public'::regnamespace AND conname ILIKE '%cohort%'",
                    Int::class.java,
                )
                val oldIndexCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname ILIKE '%cohort%'",
                    Int::class.java,
                )
                val ambiguousActiveUserIndexCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM pg_indexes WHERE schemaname = 'public' AND indexname ILIKE '%active_user%'",
                    Int::class.java,
                )
                val oldFunctionBodyCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM pg_proc
                    WHERE pronamespace = 'public'::regnamespace
                      AND prokind = 'f'
                      AND pg_get_functiondef(oid) ILIKE '%cohort%'
                    """.trimIndent(),
                    Int::class.java,
                )

                oldTableCount shouldBe 0
                oldColumnCount shouldBe 0
                oldConstraintCount shouldBe 0
                oldIndexCount shouldBe 0
                ambiguousActiveUserIndexCount shouldBe 0
                oldFunctionBodyCount shouldBe 0
            }
        }

        `when`("legacy 운영진 구조와 운영 행위자 FK를 조회하면") {
            then("기존 권한 테이블은 제거되고 모든 운영 행위자는 Staff를 참조한다") {
                val legacyColumnCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND column_name IN (
                          'is_admin',
                          'registered_by_membership_id',
                          'reviewed_by_membership_id',
                          'last_issued_by_membership_id',
                          'created_by_membership_id',
                          'author_membership_id',
                          'changed_by_membership_id',
                          'assigned_by_membership_id',
                          'assignment_status',
                          'assigned_by_user_id',
                          'assigned_at'
                      )
                    """.trimIndent(),
                    Int::class.java,
                )
                val staffActorColumnCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.columns c
                    JOIN (
                        VALUES
                            ('generation_roster_entries', 'registered_by_staff_id'),
                            ('membership_applications', 'reviewed_by_staff_id'),
                            ('session_attendance_code_states', 'last_issued_by_staff_id'),
                            ('audience_sets', 'created_by_staff_id'),
                            ('posts', 'author_staff_id'),
                            ('attendance_record_histories', 'changed_by_staff_id'),
                            ('attendance_reports', 'resolved_by_staff_id'),
                            ('attendance_report_histories', 'resolved_by_staff_id'),
                            ('attendance_report_histories', 'changed_by_staff_id'),
                            ('attendance_records', 'excused_by_staff_id'),
                            ('attendance_record_histories', 'excused_by_staff_id'),
                            ('post_image_uploads', 'owner_staff_id'),
                            ('post_creation_requests', 'actor_staff_id'),
                            ('attendance_records', 'staff_override_by_staff_id'),
                            ('attendance_records', 'badge_verified_by_staff_id'),
                            ('members', 'reviewed_by_staff_id'),
                            ('member_review_histories', 'reviewed_by_staff_id'),
                            ('user_admin_name_changes', 'changed_by_staff_id'),
                            ('afterparties', 'created_by_staff_id'),
                            ('afterparty_response_histories', 'changed_by_staff_id'),
                            ('impromptu', 'closed_by_staff_id')
                    ) expected(table_name, column_name)
                      ON expected.table_name = c.table_name
                     AND expected.column_name = c.column_name
                    WHERE c.table_schema = 'public'
                    """.trimIndent(),
                    Int::class.java,
                )
                val assignmentConstraintCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM pg_constraint
                    WHERE connamespace = 'public'::regnamespace
                      AND conname ILIKE '%attendance_report%assignment%'
                    """.trimIndent(),
                    Int::class.java,
                )
                val legacyStaffTableCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.tables
                    WHERE table_schema = 'public'
                      AND table_name IN (
                          'generation_staff', 'user_global_authorities',
                          'generation_authority_policies', 'generation_authority_policy_histories',
                          'audience_staff_targets'
                      )
                    """.trimIndent(),
                    Int::class.java,
                )
                val staffForeignKeyCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM pg_constraint constraint_record
                    WHERE constraint_record.contype = 'f'
                      AND constraint_record.confrelid = 'staff'::regclass
                      AND constraint_record.conname <> 'fk_staff_sessions_staff'
                    """.trimIndent(),
                    Int::class.java,
                )

                legacyColumnCount shouldBe 0
                staffActorColumnCount shouldBe 21
                assignmentConstraintCount shouldBe 0
                legacyStaffTableCount shouldBe 0
                staffForeignKeyCount shouldBe 28
                jdbcTemplate.queryForObject(
                    """SELECT count(*) FROM pg_constraint
                       WHERE contype='f' AND conrelid='user_admin_name_changes'::regclass
                         AND confrelid='staff'::regclass""".trimIndent(), Int::class.java,
                ) shouldBe 1
                jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.key_column_usage key_column
                    JOIN information_schema.constraint_column_usage referenced
                      USING (constraint_catalog, constraint_schema, constraint_name)
                    WHERE key_column.table_schema = 'public' AND key_column.table_name = 'impromptu'
                      AND key_column.column_name = 'closed_by_staff_id'
                      AND referenced.table_name = 'staff' AND referenced.column_name = 'id'
                    """.trimIndent(), Int::class.java,
                ) shouldBe 1
            }
        }

        `when`("Position 소유 컬럼과 제약을 조회하면") {
            then("현재값은 Membership에만 존재한다") {
                val memberPositionColumnCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND table_name = 'members'
                      AND column_name = 'position'
                    """.trimIndent(),
                    Int::class.java,
                )
                val membershipPositionColumnCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND table_name = 'memberships'
                      AND column_name = 'position'
                    """.trimIndent(),
                    Int::class.java,
                )
                val membershipPositionConstraintCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM pg_constraint
                    WHERE connamespace = 'public'::regnamespace
                      AND conname = 'ck_memberships_position'
                    """.trimIndent(),
                    Int::class.java,
                )

                memberPositionColumnCount shouldBe 0
                membershipPositionColumnCount shouldBe 1
                membershipPositionConstraintCount shouldBe 1
            }
        }
    }

    given("Position을 가진 Membership") {
        `when`("허용된 Position과 legacy FLUTTER 값을 저장하면") {
            then("허용된 값만 저장된다") {
                val generationId = insertGeneration(jdbcTemplate, 134)
                val serverUserId = insertUserAndReturnId(jdbcTemplate, "+821033333329", "server-position-member")
                val flutterUserId = insertUserAndReturnId(jdbcTemplate, "+821033333328", "flutter-position-member")

                jdbcTemplate.update(
                    """
                    INSERT INTO memberships (
                        user_id, generation_id, joined_as, status, position, joined_at, status_changed_at
                    ) VALUES (?, ?, 'PLAYER', 'PLAYER', 'SERVER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """.trimIndent(),
                    serverUserId,
                    generationId,
                ) shouldBe 1

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO memberships (
                            user_id, generation_id, joined_as, status, position, joined_at, status_changed_at
                        ) VALUES (?, ?, 'PLAYER', 'PLAYER', 'FLUTTER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                        """.trimIndent(),
                        flutterUserId,
                        generationId,
                    )
                }
            }
        }
    }

    given("서로 다른 기수의 세션과 멤버십") {
        `when`("하나의 출석 기록으로 연결하면") {
            then("기수 복합 외래 키가 저장을 거부한다") {
                val generation29 = insertGeneration(jdbcTemplate, 29)
                val generation30 = insertGeneration(jdbcTemplate, 30)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821011111111", "cross-generation-user")
                val membershipId = insertMembership(jdbcTemplate, userId, generation30)
                val sessionId = insertSession(jdbcTemplate, generation29)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO attendance_records (generation_id, session_id, membership_id)
                        VALUES (?, ?, ?)
                        """.trimIndent(),
                        generation29,
                        sessionId,
                        membershipId,
                    )
                }
            }
        }
    }

    given("출석한 플레이어의 출석 기록") {
        `when`("지각과 조퇴를 함께 기록하면") {
            then("서로 다른 출결 사실로 저장된다") {
                val generationId = insertGeneration(jdbcTemplate, 31)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821022222222", "incident-user")
                val membershipId = insertMembership(jdbcTemplate, userId, generationId)
                val sessionId = insertSession(jdbcTemplate, generationId)
                val attendanceRecordId = jdbcTemplate.queryForObject(
                    """
                    INSERT INTO attendance_records (
                        generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method
                    ) VALUES (?, ?, ?, 'PRESENT', CURRENT_TIMESTAMP, 'CODE')
                    RETURNING id
                    """.trimIndent(),
                    Long::class.java,
                    generationId,
                    sessionId,
                    membershipId,
                )!!

                jdbcTemplate.update(
                    """
                    INSERT INTO attendance_incidents (attendance_record_id, incident_type, occurred_at)
                    VALUES (?, 'LATE', CURRENT_TIMESTAMP), (?, 'EARLY_LEAVE', CURRENT_TIMESTAMP)
                    """.trimIndent(),
                    attendanceRecordId,
                    attendanceRecordId,
                ) shouldBe 2
            }
        }
    }

    given("미배정 출결 보고") {
        `when`("대상 세션만 임의로 저장하면") {
            then("배정 상태 CHECK가 저장을 거부한다") {
                val generationId = insertGeneration(jdbcTemplate, 32)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821033333333", "report-user")
                val membershipId = insertMembership(jdbcTemplate, userId, generationId)
                val sessionId = insertSession(jdbcTemplate, generationId)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO attendance_reports (
                            generation_id,
                            membership_id,
                            reporting_week_start,
                            resolution_status,
                            target_session_id,
                            submitted_at
                        ) VALUES (?, ?, DATE '2026-10-12', 'PENDING', ?, CURRENT_TIMESTAMP)
                        """.trimIndent(),
                        generationId,
                        membershipId,
                        sessionId,
                    )
                }
            }
        }
    }

    given("기수별 공결과 STAFF 출석 인증") {
        `when`("같은 Membership에 두 세션의 공결을 저장하면") {
            then("기수별 최대 1회 제약이 두 번째 공결을 거부한다") {
                val generationId = insertGeneration(jdbcTemplate, 132)
                val memberUserId = insertUserAndReturnId(jdbcTemplate, "+821033333332", "excused-member")
                val staffId = insertStaffAndReturnId(jdbcTemplate, "excused-staff")
                val membershipId = insertMembership(jdbcTemplate, memberUserId, generationId)
                val firstSessionId = insertSession(jdbcTemplate, generationId)
                val secondSessionId = insertSession(jdbcTemplate, generationId, dayOffset = 7)

                jdbcTemplate.update(
                    """
                    INSERT INTO attendance_records (
                        generation_id, session_id, membership_id, presence_status,
                        excused_absence_reason, excused_by_staff_id, excused_at
                    ) VALUES (?, ?, ?, 'EXCUSED_ABSENCE', '병원 진료', ?, CURRENT_TIMESTAMP)
                    """.trimIndent(),
                    generationId,
                    firstSessionId,
                    membershipId,
                    staffId,
                ) shouldBe 1

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO attendance_records (
                            generation_id, session_id, membership_id, presence_status,
                            excused_absence_reason, excused_by_staff_id, excused_at
                        ) VALUES (?, ?, ?, 'EXCUSED_ABSENCE', '가족 행사', ?, CURRENT_TIMESTAMP)
                        """.trimIndent(),
                        generationId,
                        secondSessionId,
                        membershipId,
                        staffId,
                    )
                }
            }
        }

        `when`("STAFF와 legacy ADMIN 인증 값을 저장하면") {
            then("STAFF만 현재 verification method로 허용한다") {
                val generationId = insertGeneration(jdbcTemplate, 133)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821033333330", "staff-verified-member")
                val membershipId = insertMembership(jdbcTemplate, userId, generationId)
                val staffSessionId = insertSession(jdbcTemplate, generationId)
                val legacySessionId = insertSession(jdbcTemplate, generationId, dayOffset = 7)

                jdbcTemplate.update(
                    """
                    INSERT INTO attendance_records (
                        generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method
                    ) VALUES (?, ?, ?, 'PRESENT', CURRENT_TIMESTAMP, 'STAFF')
                    """.trimIndent(),
                    generationId,
                    staffSessionId,
                    membershipId,
                ) shouldBe 1

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO attendance_records (
                            generation_id, session_id, membership_id, presence_status, checked_in_at, verification_method
                        ) VALUES (?, ?, ?, 'PRESENT', CURRENT_TIMESTAMP, 'ADMIN')
                        """.trimIndent(),
                        generationId,
                        legacySessionId,
                        membershipId,
                    )
                }
            }
        }
    }

    given("게시글 이미지 메타데이터") {
        `when`("허용하지 않는 MIME 타입을 저장하면") {
            then("이미지 타입 CHECK가 저장을 거부한다") {
                val postId = insertPost(jdbcTemplate, 33, "+821044444444", "post-user")

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO post_images (
                            post_id, storage_key, original_filename, content_type, size_bytes, display_order
                        ) VALUES (?, 'posts/image.gif', 'image.gif', 'image/gif', 1024, 0)
                        """.trimIndent(),
                        postId,
                    )
                }
            }
        }
    }

    given("가입 대기 신청") {
        `when`("검토 정보 없이 승인 상태로 저장하면") {
            then("신청 상태 CHECK가 저장을 거부한다") {
                val generationId = insertGeneration(jdbcTemplate, 34)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821055555555", "application-user")

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO membership_applications (
                            user_id,
                            generation_id,
                            applied_name,
                            applied_phone_number,
                            status,
                            submitted_at
                        ) VALUES (?, ?, '신청자', '+821055555555', 'APPROVED', CURRENT_TIMESTAMP)
                        """.trimIndent(),
                        userId,
                        generationId,
                    )
                }
            }
        }
    }

    given("세션의 현재 출석 코드 상태") {
        `when`("출석 코드를 재발급하면") {
            then("같은 행의 현재값과 리비전만 갱신된다") {
                val generationId = insertGeneration(jdbcTemplate, 35)
                val staffId = insertStaffAndReturnId(jdbcTemplate, "code-staff")
                val sessionId = insertSession(jdbcTemplate, generationId)

                jdbcTemplate.update(
                    """
                    INSERT INTO session_attendance_code_states (
                        session_id,
                        generation_id,
                        current_code,
                        revision,
                        first_issued_at,
                        last_issued_at,
                        last_issued_by_staff_id
                    ) VALUES (?, ?, 1234, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)
                    """.trimIndent(),
                    sessionId,
                    generationId,
                    staffId,
                ) shouldBe 1

                jdbcTemplate.update(
                    """
                    UPDATE session_attendance_code_states
                    SET current_code = 5678,
                        revision = revision + 1,
                        last_issued_at = CURRENT_TIMESTAMP,
                        last_issued_by_staff_id = ?
                    WHERE session_id = ?
                    """.trimIndent(),
                    staffId,
                    sessionId,
                ) shouldBe 1

                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM session_attendance_code_states WHERE session_id = ?",
                    Int::class.java,
                    sessionId,
                ) shouldBe 1
                jdbcTemplate.queryForObject(
                    "SELECT revision FROM session_attendance_code_states WHERE session_id = ?",
                    Long::class.java,
                    sessionId,
                ) shouldBe 2L
            }
        }

        `when`("같은 세션의 현재 상태를 두 번 생성하면") {
            then("세션 PK가 중복 생성을 거부한다") {
                val generationId = insertGeneration(jdbcTemplate, 36)
                val staffId = insertStaffAndReturnId(jdbcTemplate, "duplicate-code-staff")
                val sessionId = insertSession(jdbcTemplate, generationId)

                insertAttendanceCodeState(jdbcTemplate, sessionId, generationId, staffId)

                shouldThrow<DataIntegrityViolationException> {
                    insertAttendanceCodeState(jdbcTemplate, sessionId, generationId, staffId)
                }
            }
        }

        `when`("범위를 벗어난 코드를 저장하면") {
            then("코드 CHECK 제약조건이 저장을 거부한다") {
                val generationId = insertGeneration(jdbcTemplate, 37)
                val staffId = insertStaffAndReturnId(jdbcTemplate, "invalid-code-staff")
                val sessionId = insertSession(jdbcTemplate, generationId)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO session_attendance_code_states (
                            session_id, generation_id, current_code, revision,
                            first_issued_at, last_issued_at, last_issued_by_staff_id
                        ) VALUES (
                            ?, ?, 999, 1,
                            TIMESTAMPTZ '2026-10-17 13:00:00+09',
                            TIMESTAMPTZ '2026-10-17 13:00:00+09',
                            ?
                        )
                        """.trimIndent(),
                        sessionId,
                        generationId,
                        staffId,
                    )
                }
            }
        }

        `when`("최초 발급보다 이전인 마지막 발급 시각을 저장하면") {
            then("발급 시각 CHECK 제약조건이 저장을 거부한다") {
                val generationId = insertGeneration(jdbcTemplate, 40)
                val staffId = insertStaffAndReturnId(jdbcTemplate, "invalid-code-time-staff")
                val sessionId = insertSession(jdbcTemplate, generationId)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO session_attendance_code_states (
                            session_id, generation_id, current_code, revision,
                            first_issued_at, last_issued_at, last_issued_by_staff_id
                        ) VALUES (
                            ?, ?, 1234, 1,
                            TIMESTAMPTZ '2026-10-17 13:00:00+09',
                            TIMESTAMPTZ '2026-10-17 12:00:00+09',
                            ?
                        )
                        """.trimIndent(),
                        sessionId,
                        generationId,
                        staffId,
                    )
                }
            }
        }

        `when`("존재하지 않는 운영진을 마지막 발급자로 저장하면") {
            then("Staff 외래 키가 저장을 거부한다") {
                val sessionGenerationId = insertGeneration(jdbcTemplate, 38)
                val sessionId = insertSession(jdbcTemplate, sessionGenerationId)

                shouldThrow<DataIntegrityViolationException> {
                    insertAttendanceCodeState(
                        jdbcTemplate,
                        sessionId,
                        sessionGenerationId,
                        Long.MAX_VALUE,
                    )
                }
            }
        }
    }

    given("유효한 OIDC 사용자 데이터") {
        `when`("정규화된 전화번호와 이메일을 저장하면") {
            then("사용자 행이 저장된다") {
                val user = fixtureMonkey.userRecord(
                    phoneNumber = "+821012345678",
                    oidcProvider = "APPLE",
                    oidcSubject = "apple-subject",
                    oidcEmail = "member@privaterelay.appleid.com",
                )

                insertUser(jdbcTemplate, user) shouldBe 1
            }
        }

        `when`("OIDC 이메일 없이 저장하면") {
            then("값이 없는 이메일을 허용한다") {
                val user = fixtureMonkey.userRecord(
                    name = "이메일 미제공 회원",
                    phoneNumber = "+821012345679",
                    oidcProvider = "KAKAO",
                    oidcSubject = "kakao-subject",
                    oidcEmail = null,
                )

                insertUser(jdbcTemplate, user) shouldBe 1
            }
        }
    }

    given("PostgreSQL 데이터 소스") {
        `when`("준비 구문 설정을 조회하면") {
            then("서버 준비 구문이 비활성화되어 있다") {
                val hikariDataSource = dataSource as HikariDataSource
                hikariDataSource.dataSourceProperties["prepareThreshold"].toString() shouldBe "0"

                dataSource.connection.use { connection ->
                    connection.unwrap(PGConnection::class.java).prepareThreshold shouldBe 0
                }
            }
        }
    }
}) {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan("backend.yappplus")
    @Import(
        UserJpaEntity::class,
        GenerationJpaEntity::class,
        MembershipJpaEntity::class,
        MembershipStatusHistoryJpaEntity::class,
        SessionJpaEntity::class,
        AttendanceRecordJpaEntity::class,
        AttendanceIncidentJpaEntity::class,
        AttendanceRecordHistoryJpaEntity::class,
        AttendanceRecordHistoryIncidentJpaEntity::class,
        SessionAttendanceCodeStateJpaEntity::class,
        PostCategoryJpaEntity::class,
        AudienceSetJpaEntity::class,
        AudienceRoleTargetJpaEntity::class,
        AudienceUserTargetJpaEntity::class,
        PostJpaEntity::class,
        AssignmentPostDetailJpaEntity::class,
        PostImageJpaEntity::class,
        PostAcknowledgementJpaEntity::class,
        GenerationRosterEntryJpaEntity::class,
        MembershipApplicationJpaEntity::class,
    )
    class TestApplication {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
    }
}

private data class UserRecord(
    val name: String,
    val phoneNumber: String,
    val oidcProvider: String,
    val oidcSubject: String,
    val oidcEmail: String?,
)

private fun FixtureMonkey.userRecord(
    name: String = "테스트 회원",
    phoneNumber: String,
    oidcProvider: String,
    oidcSubject: String,
    oidcEmail: String?,
): UserRecord = giveMeKotlinBuilder<UserRecord>()
    .setExp(UserRecord::name, name)
    .setExp(UserRecord::phoneNumber, phoneNumber)
    .setExp(UserRecord::oidcProvider, oidcProvider)
    .setExp(UserRecord::oidcSubject, oidcSubject)
    .setExp(UserRecord::oidcEmail, oidcEmail)
    .sample()

private fun insertUser(
    jdbcTemplate: JdbcTemplate,
    user: UserRecord,
): Int = jdbcTemplate.update(
    """
    INSERT INTO users (name, phone_number, oidc_provider, oidc_subject, oidc_email)
    VALUES (?, ?, ?, ?, ?)
    """.trimIndent(),
    user.name,
    user.phoneNumber,
    user.oidcProvider,
    user.oidcSubject,
    user.oidcEmail,
)

private fun insertGeneration(jdbcTemplate: JdbcTemplate, number: Int): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO generations (number, name, activity_started_at, activity_ended_at)
    VALUES (?, ?, ?, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
    java.time.LocalDate.of(1800 + number, 1, 1),
    java.time.LocalDate.of(1800 + number, 12, 31),
)!!

private fun insertUserAndReturnId(
    jdbcTemplate: JdbcTemplate,
    phoneNumber: String,
    oidcSubject: String,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO users (name, phone_number, oidc_provider, oidc_subject)
    VALUES ('테스트 회원', ?, 'APPLE', ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    phoneNumber,
    oidcSubject,
)!!

private fun insertMembership(
    jdbcTemplate: JdbcTemplate,
    userId: Long,
    generationId: Long,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO memberships (
        user_id, generation_id, joined_as, status, joined_at, status_changed_at
    ) VALUES (?, ?, 'PLAYER', 'PLAYER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    userId,
    generationId,
)!!

private fun insertStaffAndReturnId(jdbcTemplate: JdbcTemplate, loginId: String): Long =
    jdbcTemplate.queryForObject(
        "INSERT INTO staff (login_id, password_hash) VALUES (?, crypt('test-password', gen_salt('bf', 12))) RETURNING id",
        Long::class.java,
        loginId,
    )!!

private fun insertSession(
    jdbcTemplate: JdbcTemplate,
    generationId: Long,
    dayOffset: Int = 0,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO sessions (
        generation_id, name, session_type, starts_at, ends_at, location_name, location_url
    ) VALUES (
        ?, '정기 세션', 'REGULAR',
        TIMESTAMPTZ '2026-10-17 14:00:00+09' + (? * INTERVAL '1 day'),
        TIMESTAMPTZ '2026-10-17 18:00:00+09' + (? * INTERVAL '1 day'),
        '세션장',
        'https://example.com/location'
    )
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    generationId,
    dayOffset,
    dayOffset,
)!!

private fun insertPost(
    jdbcTemplate: JdbcTemplate,
    generationNumber: Int,
    phoneNumber: String,
    oidcSubject: String,
): Long {
    val generationId = insertGeneration(jdbcTemplate, generationNumber)
    insertUserAndReturnId(jdbcTemplate, phoneNumber, oidcSubject)
    val staffId = insertStaffAndReturnId(jdbcTemplate, "$oidcSubject-staff")
    val audienceSetId = jdbcTemplate.queryForObject(
        """
        INSERT INTO audience_sets (owner_generation_id, created_by_staff_id)
        VALUES (?, ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        generationId,
        staffId,
    )!!
    jdbcTemplate.update(
        """
        INSERT INTO audience_role_targets (audience_set_id, target_scope, membership_role)
        VALUES (?, 'GENERATION', 'PLAYER')
        """.trimIndent(),
        audienceSetId,
    )

    return jdbcTemplate.queryForObject(
        """
        INSERT INTO posts (
            generation_id,
            author_staff_id,
            visibility_audience_set_id,
            category_code,
            audience_kind,
            audience_group,
            title,
            content_markdown,
            published_at
        ) VALUES (?, ?, ?, 'SESSION', 'GROUP', 'PLAYER', '공지', '내용', CURRENT_TIMESTAMP)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        generationId,
        staffId,
        audienceSetId,
    )!!
}

private fun insertAttendanceCodeState(
    jdbcTemplate: JdbcTemplate,
    sessionId: Long,
    generationId: Long,
    staffId: Long,
): Int = jdbcTemplate.update(
    """
    INSERT INTO session_attendance_code_states (
        session_id,
        generation_id,
        current_code,
        revision,
        first_issued_at,
        last_issued_at,
        last_issued_by_staff_id
    ) VALUES (?, ?, 1234, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)
    """.trimIndent(),
    sessionId,
    generationId,
    staffId,
)
