package backend.yappplus.user

import com.navercorp.fixturemonkey.FixtureMonkey
import com.navercorp.fixturemonkey.kotlin.KotlinPlugin
import com.navercorp.fixturemonkey.kotlin.giveMeKotlinBuilder
import com.navercorp.fixturemonkey.kotlin.setExp
import java.time.Instant

private val fixtureMonkey = FixtureMonkey.builder()
    .plugin(KotlinPlugin())
    .build()

internal fun aMembership(
    joinedAs: MembershipEntryRole = MembershipEntryRole.PLAYER,
    status: MembershipStatus = MembershipStatus.PLAYER,
    position: Position? = null,
    joinedAt: Instant = Instant.parse("2026-10-01T00:00:00Z"),
    statusChangedAt: Instant = joinedAt,
    withdrawnAt: Instant? = null,
): Membership = fixtureMonkey.giveMeKotlinBuilder<Membership>()
    .setExp(Membership::id, null)
    .setExp(Membership::userId, UserId(1))
    .setExp(Membership::generationId, GenerationId(28))
    .setExp(Membership::joinedAs, joinedAs)
    .setExp(Membership::status, status)
    .setExp(Membership::position, position)
    .setExp(Membership::joinedAt, joinedAt)
    .setExp(Membership::statusChangedAt, statusChangedAt)
    .setExp(Membership::withdrawnAt, withdrawnAt)
    .sample()

internal fun aUser(
    name: String = "테스트 회원",
    oidcEmail: OidcEmail? = OidcEmail("member@privaterelay.appleid.com"),
): User = fixtureMonkey.giveMeKotlinBuilder<User>()
    .setExp(User::id, null)
    .setExp(User::name, name)
    .setExp(User::phoneNumber, PhoneNumber("+821012345678"))
    .setExp(User::oidcProvider, OidcProvider.APPLE)
    .setExp(User::oidcSubject, OidcSubject("apple-subject"))
    .setExp(User::oidcEmail, oidcEmail)
    .sample()
