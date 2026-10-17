package backend.yappplus.user.persistence

import backend.yappplus.attendance.persistence.AttendanceIncidentJpaEntity
import backend.yappplus.attendance.persistence.AttendanceRecordHistoryIncidentJpaEntity
import backend.yappplus.attendance.persistence.AttendanceRecordHistoryJpaEntity
import backend.yappplus.attendance.persistence.AttendanceRecordJpaEntity
import backend.yappplus.attendance.persistence.AttendanceReportHistoryItemJpaEntity
import backend.yappplus.attendance.persistence.AttendanceReportHistoryJpaEntity
import backend.yappplus.attendance.persistence.AttendanceReportItemJpaEntity
import backend.yappplus.attendance.persistence.AttendanceReportJpaEntity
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
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import javax.sql.DataSource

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
    private val jdbcTemplate: JdbcTemplate,
) : BehaviorSpec({
    val fixtureMonkey = FixtureMonkey.builder()
        .plugin(KotlinPlugin())
        .build()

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
                          'cohorts',
                          'memberships',
                          'membership_status_histories',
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
                          'cohort_roster_entries',
                          'membership_applications',
                          'session_attendance_code_states',
                          'generation_staff',
                          'user_global_authorities',
                          'generation_authority_policies',
                          'generation_authority_policy_histories'
                      )
                    """.trimIndent(),
                    Int::class.java,
                )

                tableCount shouldBe 28
            }
        }
    }

    given("서로 다른 기수의 세션과 멤버십") {
        `when`("하나의 출석 기록으로 연결하면") {
            then("기수 복합 외래 키가 저장을 거부한다") {
                val cohort29 = insertCohort(jdbcTemplate, 29)
                val cohort30 = insertCohort(jdbcTemplate, 30)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821011111111", "cross-cohort-user")
                val membershipId = insertMembership(jdbcTemplate, userId, cohort30, false)
                val sessionId = insertSession(jdbcTemplate, cohort29)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO attendance_records (cohort_id, session_id, membership_id)
                        VALUES (?, ?, ?)
                        """.trimIndent(),
                        cohort29,
                        sessionId,
                        membershipId,
                    )
                }
            }
        }
    }

    given("기수별 STAFF와 Membership") {
        `when`("같은 User와 기수에 Membership와 STAFF를 함께 저장하면") {
            then("데이터베이스 트리거가 양쪽 순서 모두를 거부한다") {
                val membershipCohortId = insertCohort(jdbcTemplate, 41)
                val staffCohortId = insertCohort(jdbcTemplate, 42)
                val membershipUserId = insertUserAndReturnId(jdbcTemplate, "+821011111112", "overlap-membership")
                val staffUserId = insertUserAndReturnId(jdbcTemplate, "+821011111113", "overlap-staff")

                insertMembership(jdbcTemplate, membershipUserId, membershipCohortId, false)
                shouldThrow<DataAccessException> {
                    insertGenerationStaff(jdbcTemplate, membershipUserId, membershipCohortId)
                }
            }

            then("STAFF를 먼저 저장한 경우에도 Membership 저장을 거부한다") {
                val cohortId = insertCohort(jdbcTemplate, 43)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821011111114", "overlap-staff-first")
                insertGenerationStaff(jdbcTemplate, userId, cohortId)
                shouldThrow<DataAccessException> {
                    insertMembership(jdbcTemplate, userId, cohortId, false)
                }
            }
        }
    }

    given("출석한 플레이어의 출석 기록") {
        `when`("지각과 조퇴를 함께 기록하면") {
            then("서로 다른 출결 사실로 저장된다") {
                val cohortId = insertCohort(jdbcTemplate, 31)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821022222222", "incident-user")
                val membershipId = insertMembership(jdbcTemplate, userId, cohortId, false)
                val sessionId = insertSession(jdbcTemplate, cohortId)
                val attendanceRecordId = jdbcTemplate.queryForObject(
                    """
                    INSERT INTO attendance_records (
                        cohort_id, session_id, membership_id, presence_status, checked_in_at, verification_method
                    ) VALUES (?, ?, ?, 'PRESENT', CURRENT_TIMESTAMP, 'CODE')
                    RETURNING id
                    """.trimIndent(),
                    Long::class.java,
                    cohortId,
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
                val cohortId = insertCohort(jdbcTemplate, 32)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821033333333", "report-user")
                val membershipId = insertMembership(jdbcTemplate, userId, cohortId, false)
                val sessionId = insertSession(jdbcTemplate, cohortId)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO attendance_reports (
                            cohort_id,
                            membership_id,
                            reporting_week_start,
                            assignment_status,
                            target_session_id,
                            submitted_at
                        ) VALUES (?, ?, DATE '2026-10-12', 'PENDING_ASSIGNMENT', ?, CURRENT_TIMESTAMP)
                        """.trimIndent(),
                        cohortId,
                        membershipId,
                        sessionId,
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
                val cohortId = insertCohort(jdbcTemplate, 34)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821055555555", "application-user")

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO membership_applications (
                            user_id,
                            cohort_id,
                            applied_name,
                            applied_phone_number,
                            status,
                            submitted_at
                        ) VALUES (?, ?, '신청자', '+821055555555', 'APPROVED', CURRENT_TIMESTAMP)
                        """.trimIndent(),
                        userId,
                        cohortId,
                    )
                }
            }
        }
    }

    given("세션의 현재 출석 코드 상태") {
        `when`("출석 코드를 재발급하면") {
            then("같은 행의 현재값과 리비전만 갱신된다") {
                val cohortId = insertCohort(jdbcTemplate, 35)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821066666666", "code-admin")
                val adminMembershipId = insertMembership(jdbcTemplate, userId, cohortId, true)
                val sessionId = insertSession(jdbcTemplate, cohortId)

                jdbcTemplate.update(
                    """
                    INSERT INTO session_attendance_code_states (
                        session_id,
                        cohort_id,
                        current_code,
                        revision,
                        first_issued_at,
                        last_issued_at,
                        last_issued_by_membership_id
                    ) VALUES (?, ?, 1234, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)
                    """.trimIndent(),
                    sessionId,
                    cohortId,
                    adminMembershipId,
                ) shouldBe 1

                jdbcTemplate.update(
                    """
                    UPDATE session_attendance_code_states
                    SET current_code = 5678,
                        revision = revision + 1,
                        last_issued_at = CURRENT_TIMESTAMP,
                        last_issued_by_membership_id = ?
                    WHERE session_id = ?
                    """.trimIndent(),
                    adminMembershipId,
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
                val cohortId = insertCohort(jdbcTemplate, 36)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821077777777", "duplicate-code-admin")
                val adminMembershipId = insertMembership(jdbcTemplate, userId, cohortId, true)
                val sessionId = insertSession(jdbcTemplate, cohortId)

                insertAttendanceCodeState(jdbcTemplate, sessionId, cohortId, adminMembershipId)

                shouldThrow<DataIntegrityViolationException> {
                    insertAttendanceCodeState(jdbcTemplate, sessionId, cohortId, adminMembershipId)
                }
            }
        }

        `when`("범위를 벗어난 코드를 저장하면") {
            then("코드 CHECK 제약조건이 저장을 거부한다") {
                val cohortId = insertCohort(jdbcTemplate, 37)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821088888888", "invalid-code-admin")
                val adminMembershipId = insertMembership(jdbcTemplate, userId, cohortId, true)
                val sessionId = insertSession(jdbcTemplate, cohortId)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO session_attendance_code_states (
                            session_id, cohort_id, current_code, revision,
                            first_issued_at, last_issued_at, last_issued_by_membership_id
                        ) VALUES (
                            ?, ?, 999, 1,
                            TIMESTAMPTZ '2026-10-17 13:00:00+09',
                            TIMESTAMPTZ '2026-10-17 13:00:00+09',
                            ?
                        )
                        """.trimIndent(),
                        sessionId,
                        cohortId,
                        adminMembershipId,
                    )
                }
            }
        }

        `when`("최초 발급보다 이전인 마지막 발급 시각을 저장하면") {
            then("발급 시각 CHECK 제약조건이 저장을 거부한다") {
                val cohortId = insertCohort(jdbcTemplate, 40)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821010101010", "invalid-code-time-admin")
                val adminMembershipId = insertMembership(jdbcTemplate, userId, cohortId, true)
                val sessionId = insertSession(jdbcTemplate, cohortId)

                shouldThrow<DataIntegrityViolationException> {
                    jdbcTemplate.update(
                        """
                        INSERT INTO session_attendance_code_states (
                            session_id, cohort_id, current_code, revision,
                            first_issued_at, last_issued_at, last_issued_by_membership_id
                        ) VALUES (
                            ?, ?, 1234, 1,
                            TIMESTAMPTZ '2026-10-17 13:00:00+09',
                            TIMESTAMPTZ '2026-10-17 12:00:00+09',
                            ?
                        )
                        """.trimIndent(),
                        sessionId,
                        cohortId,
                        adminMembershipId,
                    )
                }
            }
        }

        `when`("다른 기수 운영진을 마지막 발급자로 저장하면") {
            then("기수 복합 외래 키가 저장을 거부한다") {
                val sessionCohortId = insertCohort(jdbcTemplate, 38)
                val adminCohortId = insertCohort(jdbcTemplate, 39)
                val userId = insertUserAndReturnId(jdbcTemplate, "+821099999999", "cross-code-admin")
                val otherCohortAdminId = insertMembership(jdbcTemplate, userId, adminCohortId, true)
                val sessionId = insertSession(jdbcTemplate, sessionCohortId)

                shouldThrow<DataIntegrityViolationException> {
                    insertAttendanceCodeState(
                        jdbcTemplate,
                        sessionId,
                        sessionCohortId,
                        otherCohortAdminId,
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
    @Import(
        UserJpaEntity::class,
        CohortJpaEntity::class,
        MembershipJpaEntity::class,
        MembershipStatusHistoryJpaEntity::class,
        SessionJpaEntity::class,
        AttendanceRecordJpaEntity::class,
        AttendanceIncidentJpaEntity::class,
        AttendanceRecordHistoryJpaEntity::class,
        AttendanceRecordHistoryIncidentJpaEntity::class,
        AttendanceReportJpaEntity::class,
        AttendanceReportItemJpaEntity::class,
        AttendanceReportHistoryJpaEntity::class,
        AttendanceReportHistoryItemJpaEntity::class,
        SessionAttendanceCodeStateJpaEntity::class,
        PostCategoryJpaEntity::class,
        AudienceSetJpaEntity::class,
        AudienceRoleTargetJpaEntity::class,
        AudienceUserTargetJpaEntity::class,
        PostJpaEntity::class,
        AssignmentPostDetailJpaEntity::class,
        PostImageJpaEntity::class,
        PostAcknowledgementJpaEntity::class,
        CohortRosterEntryJpaEntity::class,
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

private fun insertCohort(jdbcTemplate: JdbcTemplate, number: Int): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO cohorts (number, name, activity_started_at, activity_ended_at)
    VALUES (?, ?, DATE '2026-10-01', DATE '2027-03-31')
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    number,
    "${number}기",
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
    cohortId: Long,
    isAdmin: Boolean,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO memberships (
        user_id, cohort_id, joined_as, status, is_admin, joined_at, status_changed_at
    ) VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    userId,
    cohortId,
    if (isAdmin) "OB" else "PLAYER",
    if (isAdmin) "OB" else "PLAYER",
    isAdmin,
)!!

private fun insertGenerationStaff(
    jdbcTemplate: JdbcTemplate,
    userId: Long,
    cohortId: Long,
): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO generation_staff (user_id, generation_id, granted_at, granted_by_user_id)
    VALUES (?, ?, CURRENT_TIMESTAMP, ?)
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    userId,
    cohortId,
    userId,
)!!

private fun insertSession(jdbcTemplate: JdbcTemplate, cohortId: Long): Long = jdbcTemplate.queryForObject(
    """
    INSERT INTO sessions (
        cohort_id, name, session_type, starts_at, ends_at, location_name, location_url
    ) VALUES (
        ?, '정기 세션', 'OFFLINE',
        TIMESTAMPTZ '2026-10-17 14:00:00+09',
        TIMESTAMPTZ '2026-10-17 18:00:00+09',
        '세션장',
        'https://example.com/location'
    )
    RETURNING id
    """.trimIndent(),
    Long::class.java,
    cohortId,
)!!

private fun insertPost(
    jdbcTemplate: JdbcTemplate,
    cohortNumber: Int,
    phoneNumber: String,
    oidcSubject: String,
): Long {
    val cohortId = insertCohort(jdbcTemplate, cohortNumber)
    val userId = insertUserAndReturnId(jdbcTemplate, phoneNumber, oidcSubject)
    val adminMembershipId = insertMembership(jdbcTemplate, userId, cohortId, true)
    val audienceSetId = jdbcTemplate.queryForObject(
        """
        INSERT INTO audience_sets (owner_cohort_id, created_by_membership_id)
        VALUES (?, ?)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        cohortId,
        adminMembershipId,
    )!!
    jdbcTemplate.update(
        """
        INSERT INTO audience_role_targets (audience_set_id, target_scope, membership_role)
        VALUES (?, 'COHORT', 'PLAYER')
        """.trimIndent(),
        audienceSetId,
    )

    return jdbcTemplate.queryForObject(
        """
        INSERT INTO posts (
            cohort_id,
            author_membership_id,
            visibility_audience_set_id,
            category_code,
            title,
            content_markdown,
            published_at
        ) VALUES (?, ?, ?, 'SESSION', '공지', '내용', CURRENT_TIMESTAMP)
        RETURNING id
        """.trimIndent(),
        Long::class.java,
        cohortId,
        adminMembershipId,
        audienceSetId,
    )!!
}

private fun insertAttendanceCodeState(
    jdbcTemplate: JdbcTemplate,
    sessionId: Long,
    cohortId: Long,
    adminMembershipId: Long,
): Int = jdbcTemplate.update(
    """
    INSERT INTO session_attendance_code_states (
        session_id,
        cohort_id,
        current_code,
        revision,
        first_issued_at,
        last_issued_at,
        last_issued_by_membership_id
    ) VALUES (?, ?, 1234, 1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)
    """.trimIndent(),
    sessionId,
    cohortId,
    adminMembershipId,
)
