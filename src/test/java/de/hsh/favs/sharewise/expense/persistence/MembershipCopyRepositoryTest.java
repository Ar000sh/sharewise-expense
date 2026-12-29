package de.hsh.favs.sharewise.expense.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import de.hsh.favs.sharewise.expense.ExpenseIntegrationTest;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Verifies out-of-order protection and lookup semantics of the membership read copy. */
@ExpenseIntegrationTest
class MembershipCopyRepositoryTest {

	@Autowired
	MembershipCopyRepository repo;

	@Test
	void outOfOrderEventsNeverOverwriteNewerMembershipState() {
		GroupId group = new GroupId(UUID.randomUUID());
		UserId bob = new UserId(UUID.randomUUID());
		Instant t1 = Instant.parse("2027-06-01T10:00:00Z");
		Instant t2 = Instant.parse("2027-06-01T11:00:00Z");
		Instant t3 = Instant.parse("2027-06-01T12:00:00Z");

		// MemberLeft (t2) arrives before MemberJoined (t1)
		repo.recordMembership(group, "Mallorca 2027", bob, false, t2);
		assertThat(repo.groupExists(group)).isTrue();
		assertThat(repo.findGroupName(group)).contains("Mallorca 2027");
		assertThat(repo.isActiveMember(group, bob)).isFalse();

		// Older MemberJoined (t1) is ignored
		repo.recordMembership(group, "Mallorca 2027", bob, true, t1);
		assertThat(repo.isActiveMember(group, bob)).isFalse();

		// Rejoin at newer timestamp (t3) activates Bob again
		repo.recordMembership(group, "Mallorca 2027", bob, true, t3);
		assertThat(repo.isActiveMember(group, bob)).isTrue();

		// Equal timestamp (t3) still applies (supports frozen test clocks)
		repo.recordMembership(group, "Mallorca 2027", bob, false, t3);
		assertThat(repo.isActiveMember(group, bob)).isFalse();
	}

	@Test
	void unknownGroupIsDistinguishedFromNonMember() {
		GroupId unknown = new GroupId(UUID.randomUUID());
		GroupId known = new GroupId(UUID.randomUUID());
		UserId alice = new UserId(UUID.randomUUID());
		UserId outsider = new UserId(UUID.randomUUID());
		Instant now = Instant.parse("2027-06-01T10:00:00Z");

		assertThat(repo.groupExists(unknown)).isFalse();

		repo.recordMembership(known, "Alps", alice, true, now);
		assertThat(repo.groupExists(known)).isTrue();
		assertThat(repo.isActiveMember(known, alice)).isTrue();
		assertThat(repo.isActiveMember(known, outsider)).isFalse();
	}

}
