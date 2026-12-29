package de.hsh.favs.sharewise.expense.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.hsh.favs.sharewise.expense.api.ExpenseShare;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordConfirmed;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordIgnored;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordOutcome;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordRejected;
import de.hsh.favs.sharewise.expense.domain.GroupFacts.GroupStatus;
import de.hsh.favs.sharewise.expense.shared.DomainException;
import de.hsh.favs.sharewise.expense.shared.ErrorCode;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExpenseTest {

	private static final GroupId GROUP = new GroupId(UUID.randomUUID());

	private static final UserId ALICE = new UserId(UUID.randomUUID());

	private static final UserId BOB = new UserId(UUID.randomUUID());

	private static final UserId CAROL = new UserId(UUID.randomUUID());

	private static final LocalDate DATE = LocalDate.of(2027, 6, 2);

	private static final Instant T0 = Instant.parse("2027-06-02T12:00:00Z");

	private static final Instant T1 = Instant.parse("2027-06-02T12:00:02Z");

	@Test
	void stageNewValidatesLocalRulesAndCreatesPendingExpense() {
		List<ExpenseShare> shares = EqualSplit.split(Money.eur("180.00"), List.of(ALICE, BOB, CAROL));
		Expense staged = Expense.stageNew(GROUP, new ExpenseTitle("Dinner"), BOB, BOB, Money.eur("180.00"), DATE,
				shares, SplitStrategy.EQUAL, T0);

		assertThat(staged.status()).isEqualTo(ExpenseStatus.PENDING);
		assertThat(staged.groupId()).isEqualTo(GROUP);
		assertThat(staged.paidBy()).isEqualTo(BOB);
		assertThat(staged.recordedBy()).isEqualTo(BOB);
		assertThat(staged.shares()).hasSize(3);
	}

	@Test
	void stageNewRejectsLocalViolationsImmediately() {
		assertThatThrownBy(() -> Expense.stageNew(GROUP, new ExpenseTitle("Empty"), ALICE, ALICE, Money.eur("10.00"),
				DATE, List.of(), SplitStrategy.EQUAL, T0))
			.isInstanceOfSatisfying(DomainException.class,
					e -> assertThat(e.code()).isEqualTo(ErrorCode.NO_PARTICIPANTS));

		assertThatThrownBy(() -> Expense.stageNew(GROUP, new ExpenseTitle("Dup"), ALICE, ALICE, Money.eur("10.00"),
				DATE, List.of(new ExpenseShare(ALICE, Money.eur("5.00")), new ExpenseShare(ALICE, Money.eur("5.00"))),
				SplitStrategy.EXACT, T0))
			.isInstanceOfSatisfying(DomainException.class,
					e -> assertThat(e.code()).isEqualTo(ErrorCode.NO_PARTICIPANTS));

		assertThatThrownBy(() -> Expense.stageNew(GROUP, new ExpenseTitle("Not participant"), ALICE, ALICE,
				Money.eur("10.00"), DATE, List.of(new ExpenseShare(BOB, Money.eur("10.00"))), SplitStrategy.EXACT, T0))
			.isInstanceOfSatisfying(DomainException.class,
					e -> assertThat(e.code()).isEqualTo(ErrorCode.RECORDER_NOT_PARTICIPANT));

		assertThatThrownBy(() -> Expense.stageNew(GROUP, new ExpenseTitle("Zero"), ALICE, ALICE, Money.eur("0.00"),
				DATE, List.of(new ExpenseShare(ALICE, Money.eur("0.00"))), SplitStrategy.EXACT, T0))
			.isInstanceOfSatisfying(DomainException.class,
					e -> assertThat(e.code()).isEqualTo(ErrorCode.AMOUNT_NOT_POSITIVE));

		assertThatThrownBy(() -> Expense.stageNew(GROUP, new ExpenseTitle("Mismatch"), ALICE, ALICE, Money.eur("10.00"),
				DATE, List.of(new ExpenseShare(ALICE, Money.eur("9.00"))), SplitStrategy.EXACT, T0))
			.isInstanceOfSatisfying(DomainException.class,
					e -> assertThat(e.code()).isEqualTo(ErrorCode.SHARES_NOT_TOTAL));
	}

	@Test
	void validGroupFactsConfirmPendingExpenseToActive() {
		Expense staged = stagedDinner();
		GroupFacts facts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL), false);

		RecordOutcome outcome = staged.applyGroupFactsForRecord(facts, T1);

		assertThat(outcome).isInstanceOf(RecordConfirmed.class);
		assertThat(staged.status()).isEqualTo(ExpenseStatus.ACTIVE);
		RecordConfirmed confirmed = (RecordConfirmed) outcome;
		assertThat(confirmed.event().expenseId()).isEqualTo(staged.expenseId());
		assertThat(confirmed.event().totalAmount()).isEqualTo(Money.eur("180.00"));
	}

	@Test
	void groupFactsViolationsRejectPendingExpenseInDefinedOrder() {
		assertRejectedWith(new GroupFacts(GROUP, GroupStatus.NOT_FOUND, Set.of(), false), ErrorCode.GROUP_NOT_FOUND);
		assertRejectedWith(new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, CAROL), false),
				ErrorCode.NOT_A_MEMBER);
		assertRejectedWith(new GroupFacts(GROUP, GroupStatus.CLOSED_FOR_SETTLEMENT, Set.of(ALICE, BOB, CAROL), false),
				ErrorCode.GROUP_NOT_OPEN);
		assertRejectedWith(new GroupFacts(GROUP, GroupStatus.ARCHIVED, Set.of(ALICE, BOB, CAROL), false),
				ErrorCode.GROUP_NOT_OPEN);

		Expense payerDifferent = Expense.stageNew(GROUP, new ExpenseTitle("Taxi"), ALICE, BOB, Money.eur("20.00"), DATE,
				List.of(new ExpenseShare(BOB, Money.eur("20.00"))), SplitStrategy.EQUAL, T0);
		RecordOutcome payerMissing = payerDifferent
			.applyGroupFactsForRecord(new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(BOB), false), T1);
		assertThat(payerMissing).isInstanceOfSatisfying(RecordRejected.class,
				r -> assertThat(r.reason()).isEqualTo(ErrorCode.PAYER_NOT_IN_GROUP));

		assertRejectedWith(new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB), false),
				ErrorCode.PARTICIPANT_NOT_IN_GROUP);
	}

	@Test
	void lateGroupFactsAfterTimeoutOrConfirmationAreIgnored() {
		Expense staged = stagedDinner();
		assertThat(staged.expirePendingRecord()).isPresent();
		assertThat(staged.status()).isEqualTo(ExpenseStatus.REJECTED);

		GroupFacts validFacts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL), false);
		assertThat(staged.applyGroupFactsForRecord(validFacts, T1)).isInstanceOf(RecordIgnored.class);
		assertThat(staged.status()).isEqualTo(ExpenseStatus.REJECTED);
	}

	private void assertRejectedWith(GroupFacts facts, ErrorCode expected) {
		Expense staged = stagedDinner();
		RecordOutcome outcome = staged.applyGroupFactsForRecord(facts, T1);
		assertThat(outcome).isInstanceOfSatisfying(RecordRejected.class,
				r -> assertThat(r.reason()).isEqualTo(expected));
		assertThat(staged.status()).isEqualTo(ExpenseStatus.REJECTED);
	}

	private static Expense stagedDinner() {
		List<ExpenseShare> shares = EqualSplit.split(Money.eur("180.00"), List.of(ALICE, BOB, CAROL));
		return Expense.stageNew(GROUP, new ExpenseTitle("Dinner"), BOB, BOB, Money.eur("180.00"), DATE, shares,
				SplitStrategy.EQUAL, T0);
	}

}
