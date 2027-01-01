package de.hsh.favs.sharewise.expense.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.hsh.favs.sharewise.expense.api.ExpenseShare;
import de.hsh.favs.sharewise.expense.domain.Expense.ChangeIgnored;
import de.hsh.favs.sharewise.expense.domain.Expense.ChangeRejected;
import de.hsh.favs.sharewise.expense.domain.Expense.CorrectionConfirmed;
import de.hsh.favs.sharewise.expense.domain.Expense.PendingChangeOutcome;
import de.hsh.favs.sharewise.expense.domain.Expense.RemovalConfirmed;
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

class ExpenseCorrectionTest {

	private static final GroupId GROUP = new GroupId(UUID.randomUUID());

	private static final UserId ALICE = new UserId(UUID.randomUUID());

	private static final UserId BOB = new UserId(UUID.randomUUID());

	private static final UserId CAROL = new UserId(UUID.randomUUID());

	private static final UserId DAVE = new UserId(UUID.randomUUID());

	private static final LocalDate DATE = LocalDate.of(2027, 6, 2);

	private static final Instant T0 = Instant.parse("2027-06-02T12:00:00Z");

	private static final Instant T1 = Instant.parse("2027-06-02T12:01:00Z");

	private static final Instant T2 = Instant.parse("2027-06-02T12:02:00Z");

	@Test
	void stagedCorrectionPreservesConfirmedVersionUntilConfirmedAndUsesBookingReferenceAsRevisionId() {
		Expense expense = confirmedDinner();
		List<ExpenseShare> newShares = EqualSplit.split(Money.eur("200.00"), List.of(ALICE, BOB, CAROL, DAVE));
		PendingExpenseChange staged = expense.stageCorrection(new ExpenseTitle("Big Dinner"), ALICE,
				Money.eur("200.00"), DATE, newShares, SplitStrategy.EQUAL, "Receipt was 200", ALICE, T1);

		// While pending, confirmed version stays completely intact
		assertThat(expense.title().value()).isEqualTo("Dinner");
		assertThat(expense.totalAmount()).isEqualTo(Money.eur("180.00"));
		assertThat(expense.status()).isEqualTo(ExpenseStatus.ACTIVE);
		assertThat(expense.revisions()).isEmpty();
		assertThat(expense.participantsToCheckForCorrection(staged)).containsExactlyInAnyOrder(ALICE, BOB, CAROL, DAVE);

		// Concurrent change is rejected immediately with CHANGE_PENDING
		assertThatThrownBy(() -> expense.stageRemoval(BOB, T1)).isInstanceOfSatisfying(DomainException.class,
				e -> assertThat(e.code()).isEqualTo(ErrorCode.CHANGE_PENDING));

		// Admin confirms via group facts
		GroupFacts facts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL, DAVE), true);
		PendingChangeOutcome outcome = expense.applyGroupFactsForPendingChange(staged.id(), facts, T2);

		assertThat(outcome).isInstanceOf(CorrectionConfirmed.class);
		CorrectionConfirmed confirmed = (CorrectionConfirmed) outcome;
		assertThat(confirmed.event().revisionId()).isEqualTo(staged.id());
		assertThat(expense.status()).isEqualTo(ExpenseStatus.CORRECTED);
		assertThat(expense.title().value()).isEqualTo("Big Dinner");
		assertThat(expense.totalAmount()).isEqualTo(Money.eur("200.00"));
		assertThat(expense.paidBy()).isEqualTo(ALICE);
		assertThat(expense.revisions()).hasSize(1);
		assertThat(expense.revisions().getFirst().id()).isEqualTo(staged.id());
		assertThat(expense.revisions().getFirst().previousTitle().value()).isEqualTo("Dinner");
		assertThat(expense.pendingChange()).isEmpty();
	}

	@Test
	void rejectedCorrectionDropsPendingChangeAndLeavesConfirmedExpenseIntact() {
		Expense expense = confirmedDinner();
		List<ExpenseShare> newShares = EqualSplit.split(Money.eur("200.00"), List.of(ALICE, BOB));
		PendingExpenseChange staged = expense.stageCorrection(new ExpenseTitle("Edited"), BOB, Money.eur("200.00"),
				DATE, newShares, SplitStrategy.EQUAL, null, CAROL, T1);

		// Carol is neither recorder, payer nor admin
		GroupFacts facts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL), false);
		PendingChangeOutcome outcome = expense.applyGroupFactsForPendingChange(staged.id(), facts, T2);

		assertThat(outcome).isInstanceOfSatisfying(ChangeRejected.class, rejected -> {
			assertThat(rejected.reason()).isEqualTo(ErrorCode.NOT_ALLOWED_TO_CHANGE_EXPENSE);
			assertThat(rejected.bookingReference()).isEqualTo(staged.id());
			assertThat(rejected.title().value()).isEqualTo("Edited");
		});
		assertThat(expense.title().value()).isEqualTo("Dinner");
		assertThat(expense.totalAmount()).isEqualTo(Money.eur("180.00"));
		assertThat(expense.status()).isEqualTo(ExpenseStatus.ACTIVE);
		assertThat(expense.pendingChange()).isEmpty();
	}

	@Test
	void correctionRejectsWhenFormerMemberWasInOriginalExpense() {
		Expense expense = confirmedDinner();
		// New shares exclude Carol, but Carol was in the original expense and left!
		List<ExpenseShare> newShares = EqualSplit.split(Money.eur("120.00"), List.of(ALICE, BOB));
		PendingExpenseChange staged = expense.stageCorrection(new ExpenseTitle("Drop Carol"), BOB, Money.eur("120.00"),
				DATE, newShares, SplitStrategy.EQUAL, null, BOB, T1);

		// Old participants must still be asked so FORMER_MEMBER_INVOLVED triggers
		assertThat(expense.participantsToCheckForCorrection(staged)).contains(CAROL);

		GroupFacts facts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB), false);
		PendingChangeOutcome outcome = expense.applyGroupFactsForPendingChange(staged.id(), facts, T2);

		assertThat(outcome).isInstanceOfSatisfying(ChangeRejected.class,
				r -> assertThat(r.reason()).isEqualTo(ErrorCode.FORMER_MEMBER_INVOLVED));
	}

	@Test
	void stagedRemovalTransitionsToRemovedAndBlocksSubsequentChanges() {
		Expense expense = confirmedDinner();
		PendingExpenseChange staged = expense.stageRemoval(BOB, T1);

		GroupFacts facts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL), false);
		PendingChangeOutcome outcome = expense.applyGroupFactsForPendingChange(staged.id(), facts, T2);

		assertThat(outcome).isInstanceOfSatisfying(RemovalConfirmed.class,
				removed -> assertThat(removed.event().removalId()).isEqualTo(staged.id()));
		assertThat(expense.status()).isEqualTo(ExpenseStatus.REMOVED);
		assertThat(expense.pendingChange()).isEmpty();

		assertThatThrownBy(() -> expense.stageRemoval(BOB, T2)).isInstanceOfSatisfying(DomainException.class,
				e -> assertThat(e.code()).isEqualTo(ErrorCode.EXPENSE_REMOVED));
	}

	@Test
	void cannotStageChangeOnUnconfirmedPendingExpense() {
		List<ExpenseShare> shares = EqualSplit.split(Money.eur("180.00"), List.of(ALICE, BOB, CAROL));
		Expense pending = Expense.stageNew(GROUP, new ExpenseTitle("Dinner"), BOB, BOB, Money.eur("180.00"), DATE,
				shares, SplitStrategy.EQUAL, T0);

		assertThatThrownBy(() -> pending.stageRemoval(BOB, T1)).isInstanceOfSatisfying(DomainException.class,
				e -> assertThat(e.code()).isEqualTo(ErrorCode.EXPENSE_NOT_FOUND));
	}

	@Test
	void timedOutPendingChangeIgnoresLateGroupFacts() {
		Expense expense = confirmedDinner();
		PendingExpenseChange staged = expense.stageRemoval(BOB, T1);

		assertThat(expense.expirePendingChange(staged.id())).isPresent().get().satisfies(t -> {
			assertThat(t.change()).isEqualTo("REMOVE");
			assertThat(t.title().value()).isEqualTo("Dinner");
			assertThat(t.bookingReference()).isEqualTo(staged.id());
		});

		GroupFacts facts = new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL), false);
		assertThat(expense.applyGroupFactsForPendingChange(staged.id(), facts, T2)).isInstanceOf(ChangeIgnored.class);
		assertThat(expense.status()).isEqualTo(ExpenseStatus.ACTIVE);
	}

	private static Expense confirmedDinner() {
		List<ExpenseShare> shares = EqualSplit.split(Money.eur("180.00"), List.of(ALICE, BOB, CAROL));
		Expense expense = Expense.stageNew(GROUP, new ExpenseTitle("Dinner"), BOB, BOB, Money.eur("180.00"), DATE,
				shares, SplitStrategy.EQUAL, T0);
		expense.applyGroupFactsForRecord(new GroupFacts(GROUP, GroupStatus.OPEN, Set.of(ALICE, BOB, CAROL), false), T0);
		return expense;
	}

}
