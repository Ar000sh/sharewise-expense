package de.hsh.favs.sharewise.expense.application;

import de.hsh.favs.sharewise.expense.api.ExpenseCorrected;
import de.hsh.favs.sharewise.expense.api.ExpenseId;
import de.hsh.favs.sharewise.expense.api.ExpenseRecorded;
import de.hsh.favs.sharewise.expense.api.ExpenseRemoved;
import de.hsh.favs.sharewise.expense.api.ExpenseShare;
import de.hsh.favs.sharewise.expense.domain.EqualSplit;
import de.hsh.favs.sharewise.expense.domain.ExactSplit;
import de.hsh.favs.sharewise.expense.domain.Expense;
import de.hsh.favs.sharewise.expense.domain.Expense.ChangeIgnored;
import de.hsh.favs.sharewise.expense.domain.Expense.ChangeRejected;
import de.hsh.favs.sharewise.expense.domain.Expense.CorrectionConfirmed;
import de.hsh.favs.sharewise.expense.domain.Expense.PendingChangeOutcome;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordConfirmed;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordIgnored;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordOutcome;
import de.hsh.favs.sharewise.expense.domain.Expense.RecordRejected;
import de.hsh.favs.sharewise.expense.domain.Expense.RemovalConfirmed;
import de.hsh.favs.sharewise.expense.domain.Expense.TimedOutRejection;
import de.hsh.favs.sharewise.expense.domain.GroupFacts;
import de.hsh.favs.sharewise.expense.domain.PendingExpenseChange;
import de.hsh.favs.sharewise.expense.domain.PercentageSplit;
import de.hsh.favs.sharewise.expense.domain.SplitEntry;
import de.hsh.favs.sharewise.expense.domain.SplitStrategy;
import de.hsh.favs.sharewise.expense.persistence.ExpenseRepository;
import de.hsh.favs.sharewise.expense.persistence.MembershipCopyRepository;
import de.hsh.favs.sharewise.expense.shared.DomainException;
import de.hsh.favs.sharewise.expense.shared.ErrorCode;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.MoneyBody;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.Outbox;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Use cases of the expense service (architecture design §§3–4):
 * <ul>
 * <li>Writes ({@link #recordExpense}, {@link #correctExpense}, {@link #removeExpense})
 * validate local rules immediately, persist staged state together with
 * {@code group.check-expense} in the transactional outbox, and return the expense id for
 * {@code 202 Accepted}.</li>
 * <li>{@link #applyGroupFacts} resolves a staged write once {@code expense.group-facts}
 * arrives and publishes either the confirmed domain event or
 * {@code expense.rejected}.</li>
 * <li>{@link #expireTimedOutChecks} rejects staged writes that received no reply within
 * the deadline ({@code CHECK_TIMED_OUT}).</li>
 * <li>Reads ({@link #listExpenses}) answer confirmed expenses using the local membership
 * read copy without calling the group service.</li>
 * </ul>
 */
@Service
public class ExpenseService {

	private static final String GROUP_SERVICE = "group";

	private static final String CHECK_TIMED_OUT = "CHECK_TIMED_OUT";

	private static final String UNKNOWN_GROUP = "Unknown group";

	private final ExpenseRepository expenses;

	private final MembershipCopyRepository memberships;

	private final Outbox outbox;

	private final Clock clock;

	private final TransactionTemplate tx;

	private final Duration checkTimeout;

	ExpenseService(ExpenseRepository expenses, MembershipCopyRepository memberships, Outbox outbox, Clock clock,
			TransactionTemplate tx, @Value("${sharewise.expense.check-timeout:60s}") Duration checkTimeout) {
		this.expenses = expenses;
		this.memberships = memberships;
		this.outbox = outbox;
		this.clock = clock;
		this.tx = tx;
		this.checkTimeout = checkTimeout;
	}

	/**
	 * Stages a new {@code PENDING} expense and writes {@code group.check-expense} to the
	 * outbox in the same transaction. No group membership check runs here so writes never
	 * block on the group service (architecture design §4).
	 */
	@Transactional
	public ExpenseId recordExpense(RecordExpenseCommand command) {
		List<ExpenseShare> shares = shares(command.totalAmount(), command.participants(), command.splitStrategy());
		Expense staged = Expense.stageNew(command.groupId(), command.title(), command.paidBy(), command.caller(),
				command.totalAmount(), command.date(), shares, command.splitStrategy(), clock.instant());
		expenses.save(staged);
		UUID bookingReference = staged.expenseId().value();
		outbox
			.command(GROUP_SERVICE, "group.check-expense", 1,
					new CheckExpenseBody(command.groupId().value(), bookingReference, "RECORD",
							command.caller().value(), command.paidBy().value(), toUuids(staged.participantIds())),
					bookingReference.toString());
		return staged.expenseId();
	}

	/**
	 * Stages a correction on a confirmed expense and writes {@code group.check-expense}
	 * to the outbox in the same transaction. The current version remains visible until
	 * group confirms.
	 */
	@Transactional
	public ExpenseId correctExpense(CorrectExpenseCommand command) {
		Expense expense = lockedExpense(command.groupId(), command.expenseId());
		List<ExpenseShare> newShares = shares(command.totalAmount(), command.participants(), command.splitStrategy());
		PendingExpenseChange change = expense.stageCorrection(command.title(), command.paidBy(), command.totalAmount(),
				command.date(), newShares, command.splitStrategy(), command.reason(), command.caller(),
				clock.instant());
		expenses.save(expense);
		UUID bookingReference = change.id();
		outbox.command(GROUP_SERVICE, "group.check-expense", 1,
				new CheckExpenseBody(command.groupId().value(), bookingReference, "CORRECT", command.caller().value(),
						command.paidBy().value(), toUuids(expense.participantsToCheckForCorrection(change))),
				bookingReference.toString());
		return expense.expenseId();
	}

	/**
	 * Stages a soft removal on a confirmed expense and writes {@code group.check-expense}
	 * to the outbox in the same transaction.
	 */
	@Transactional
	public ExpenseId removeExpense(GroupId groupId, ExpenseId expenseId, UserId caller) {
		Expense expense = lockedExpense(groupId, expenseId);
		PendingExpenseChange change = expense.stageRemoval(caller, clock.instant());
		expenses.save(expense);
		UUID bookingReference = change.id();
		outbox.command(
				GROUP_SERVICE, "group.check-expense", 1, new CheckExpenseBody(groupId.value(), bookingReference,
						"REMOVE", caller.value(), expense.paidBy().value(), toUuids(expense.participantIds())),
				bookingReference.toString());
		return expense.expenseId();
	}

	/**
	 * Resolves either a {@code PENDING} new expense (where {@code bookingReference} is
	 * the expense id) or a staged correction/removal (where {@code bookingReference} is
	 * the {@code PendingExpenseChange} id). Runs inside the messaging receiver's
	 * transaction so claim, state update and outgoing outbox event commit atomically.
	 */
	@Transactional
	public void applyGroupFacts(UUID bookingReference, GroupFacts facts) {
		Optional<Expense> pendingNew = expenses.findByIdForUpdate(bookingReference);
		if (pendingNew.isPresent()) {
			Expense expense = pendingNew.get();
			RecordOutcome outcome = expense.applyGroupFactsForRecord(facts, clock.instant());
			switch (outcome) {
				case RecordConfirmed confirmed -> {
					expenses.save(expense);
					publishRecorded(confirmed.event());
				}
				case RecordRejected rejected -> {
					expenses.save(expense);
					publishRejected(rejected.expenseId(), rejected.groupId(), rejected.title().value(),
							rejected.expenseId().value(), "RECORD", rejected.actor(), rejected.reason().name());
				}
				case RecordIgnored ignored -> {
					// late or duplicate reply after resolution/timeout
				}
			}
			return;
		}

		Optional<Expense> withPendingChange = expenses.findByPendingChangeIdForUpdate(bookingReference);
		if (withPendingChange.isEmpty()) {
			// late reply after timeout or already resolved
			return;
		}
		Expense expense = withPendingChange.get();
		PendingChangeOutcome outcome = expense.applyGroupFactsForPendingChange(bookingReference, facts,
				clock.instant());
		switch (outcome) {
			case CorrectionConfirmed confirmed -> {
				expenses.save(expense);
				publishCorrected(confirmed.event());
			}
			case RemovalConfirmed confirmed -> {
				expenses.save(expense);
				publishRemoved(confirmed.event());
			}
			case ChangeRejected rejected -> {
				expenses.save(expense);
				publishRejected(rejected.expenseId(), rejected.groupId(), rejected.title().value(),
						rejected.bookingReference(), rejected.changeType().name(), rejected.actor(),
						rejected.reason().name());
			}
			case ChangeIgnored ignored -> {
				// late reply after timeout or already resolved
			}
		}
	}

	/**
	 * Expires staged new expenses and pending corrections/removals older than
	 * {@code checkTimeout}. Each item is locked in its own transaction so a concurrent
	 * {@link #applyGroupFacts} reply and timeout sweep can never both win.
	 */
	public int expireTimedOutChecks() {
		Instant cutoff = clock.instant().minus(checkTimeout);
		int expired = 0;

		for (UUID expenseId : expenses.findTimedOutPendingExpenseIds(cutoff)) {
			Boolean done = tx.execute(status -> expenses.findByIdForUpdate(expenseId)
				.flatMap(Expense::expirePendingRecord)
				.map(timedOut -> {
					publishTimedOut(timedOut);
					return true;
				})
				.orElse(false));
			if (Boolean.TRUE.equals(done)) {
				expired++;
			}
		}

		for (UUID bookingReference : expenses.findTimedOutPendingChangeIds(cutoff)) {
			Boolean done = tx.execute(status -> expenses.findByPendingChangeIdForUpdate(bookingReference)
				.flatMap(expense -> expense.expirePendingChange(bookingReference))
				.map(timedOut -> {
					publishTimedOut(timedOut);
					return true;
				})
				.orElse(false));
			if (Boolean.TRUE.equals(done)) {
				expired++;
			}
		}

		return expired;
	}

	/**
	 * Confirmed expenses of the group, newest first (by date, then creation time). Checks
	 * membership against the local read copy so reads stay available even if group is
	 * down (architecture design §3).
	 */
	@Transactional(readOnly = true)
	public List<Expense> listExpenses(GroupId groupId, UserId caller) {
		if (!memberships.groupExists(groupId)) {
			throw new DomainException(ErrorCode.GROUP_NOT_FOUND, "Group not found");
		}
		if (!memberships.isActiveMember(groupId, caller)) {
			throw new DomainException(ErrorCode.NOT_A_MEMBER, "You are not a member of this group");
		}
		return expenses.findConfirmedByGroupId(groupId.value());
	}

	private Expense lockedExpense(GroupId groupId, ExpenseId expenseId) {
		return expenses.findInGroupForUpdate(groupId.value(), expenseId.value())
			.orElseThrow(() -> new DomainException(ErrorCode.EXPENSE_NOT_FOUND, "Expense not found"));
	}

	private void publishRecorded(ExpenseRecorded event) {
		String groupName = groupNameOrFallback(event.groupId());
		outbox.event("expense.recorded", 1,
				new ExpenseRecordedBody(event.expenseId().value(), event.groupId().value(), groupName,
						event.paidBy().value(), event.recordedBy().value(), MoneyBody.of(event.totalAmount()),
						shareBodies(event.shares())));
	}

	private void publishCorrected(ExpenseCorrected event) {
		String groupName = groupNameOrFallback(event.groupId());
		outbox.event("expense.corrected", 1,
				new ExpenseCorrectedBody(event.expenseId().value(), event.groupId().value(), groupName,
						event.revisionId(), event.correctedBy().value(), event.previousPaidBy().value(),
						MoneyBody.of(event.previousTotalAmount()), shareBodies(event.previousShares()),
						event.paidBy().value(), MoneyBody.of(event.totalAmount()), shareBodies(event.shares())));
	}

	private void publishRemoved(ExpenseRemoved event) {
		String groupName = groupNameOrFallback(event.groupId());
		outbox.event("expense.removed", 1,
				new ExpenseRemovedBody(event.expenseId().value(), event.groupId().value(), groupName, event.removalId(),
						event.removedBy().value(), event.paidBy().value(), MoneyBody.of(event.totalAmount()),
						shareBodies(event.shares())));
	}

	private void publishTimedOut(TimedOutRejection timedOut) {
		publishRejected(timedOut.expenseId(), timedOut.groupId(), timedOut.title().value(), timedOut.bookingReference(),
				timedOut.change(), timedOut.actor(), CHECK_TIMED_OUT);
	}

	private void publishRejected(ExpenseId expenseId, GroupId groupId, String title, UUID bookingReference,
			String change, UserId actor, String reason) {
		String groupName = groupNameOrFallback(groupId);
		outbox.event("expense.rejected", 1, new ExpenseRejectedBody(expenseId.value(), groupId.value(), groupName,
				title, bookingReference, change, actor.value(), reason));
	}

	/**
	 * Reads the group's name from the local read copy, falling back to a non-null label
	 * rather than throwing. Throwing inside {@code GroupFactsHandler} would sleep on the
	 * messaging library's shared consumer thread (which serves both
	 * {@code expense.commands} and {@code expense.events}), starving
	 * {@code group.created} and causing a 36 s self-deadlock into the dead-letter queue.
	 */
	private String groupNameOrFallback(GroupId groupId) {
		return memberships.findGroupName(groupId).orElse(UNKNOWN_GROUP);
	}

	private static List<ExpenseShare> shares(Money total, List<SplitEntry> entries, SplitStrategy strategy) {
		return switch (strategy) {
			case EQUAL -> EqualSplit.split(total, entries.stream().map(SplitEntry::participantId).toList());
			case EXACT -> ExactSplit.split(total, entries);
			case PERCENTAGE -> PercentageSplit.split(total, entries);
		};
	}

	private static List<UUID> toUuids(List<UserId> users) {
		return users.stream().map(UserId::value).toList();
	}

	private static List<ShareBody> shareBodies(List<ExpenseShare> shares) {
		return shares.stream()
			.map(share -> new ShareBody(share.participantId().value(), MoneyBody.of(share.owedShare())))
			.toList();
	}

	private record CheckExpenseBody(UUID groupId, UUID bookingReference, String change, UUID actor, UUID paidBy,
			List<UUID> participants) {
	}

	private record ShareBody(UUID participantId, MoneyBody owedShare) {
	}

	private record ExpenseRecordedBody(UUID expenseId, UUID groupId, String groupName, UUID paidBy, UUID recordedBy,
			MoneyBody totalAmount, List<ShareBody> shares) {
	}

	private record ExpenseCorrectedBody(UUID expenseId, UUID groupId, String groupName, UUID revisionId,
			UUID correctedBy, UUID previousPaidBy, MoneyBody previousTotalAmount, List<ShareBody> previousShares,
			UUID paidBy, MoneyBody totalAmount, List<ShareBody> shares) {
	}

	private record ExpenseRemovedBody(UUID expenseId, UUID groupId, String groupName, UUID removalId, UUID removedBy,
			UUID paidBy, MoneyBody totalAmount, List<ShareBody> shares) {
	}

	private record ExpenseRejectedBody(UUID expenseId, UUID groupId, String groupName, String title,
			UUID bookingReference, String change, UUID actor, String reason) {
	}

}
