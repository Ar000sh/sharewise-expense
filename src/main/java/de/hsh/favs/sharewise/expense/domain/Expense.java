package de.hsh.favs.sharewise.expense.domain;

import de.hsh.favs.sharewise.expense.api.ExpenseCorrected;
import de.hsh.favs.sharewise.expense.api.ExpenseId;
import de.hsh.favs.sharewise.expense.api.ExpenseRecorded;
import de.hsh.favs.sharewise.expense.api.ExpenseRemoved;
import de.hsh.favs.sharewise.expense.api.ExpenseShare;
import de.hsh.favs.sharewise.expense.shared.DomainException;
import de.hsh.favs.sharewise.expense.shared.ErrorCode;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Something one member paid for the group, split between participants. Aggregate root of
 * the expense service (core subdomain).
 * <p>
 * Every write runs in two phases (architecture design §4): first, local rules (amounts,
 * shares, R1, R4, R18, not-removed, at-most-one pending change) are enforced immediately
 * when staging {@code PENDING} or a {@link PendingExpenseChange}; second, group-dependent
 * rules (R2, R3, R5, R6, R10, L2, L3, former members) are enforced once
 * {@link GroupFacts} arrives from the group service. Group reports facts only; this
 * aggregate owns every expense rule.
 */
@Entity
@Table(name = "expenses")
public class Expense {

	/** Result of applying {@link GroupFacts} to a {@code PENDING} new expense. */
	public sealed interface RecordOutcome permits RecordConfirmed, RecordRejected, RecordIgnored {

	}

	public record RecordConfirmed(ExpenseRecorded event) implements RecordOutcome {

	}

	public record RecordRejected(ExpenseId expenseId, GroupId groupId, ExpenseTitle title, UserId actor,
			ErrorCode reason) implements RecordOutcome {

	}

	public record RecordIgnored() implements RecordOutcome {

	}

	/** Result of applying {@link GroupFacts} to a staged correction or removal. */
	public sealed interface PendingChangeOutcome
			permits CorrectionConfirmed, RemovalConfirmed, ChangeRejected, ChangeIgnored {

	}

	public record CorrectionConfirmed(ExpenseCorrected event) implements PendingChangeOutcome {

	}

	public record RemovalConfirmed(ExpenseRemoved event) implements PendingChangeOutcome {

	}

	public record ChangeRejected(ExpenseId expenseId, GroupId groupId, UUID bookingReference,
			PendingChangeType changeType, ExpenseTitle title, UserId actor,
			ErrorCode reason) implements PendingChangeOutcome {

	}

	public record ChangeIgnored() implements PendingChangeOutcome {

	}

	/**
	 * Snapshot emitted when a staged record, correction or removal hits the 60 s timeout.
	 */
	public record TimedOutRejection(ExpenseId expenseId, GroupId groupId, UUID bookingReference, String change,
			ExpenseTitle title, UserId actor) {

	}

	@Id
	private UUID id;

	@Column(name = "group_id", nullable = false)
	private UUID groupId;

	@Column(nullable = false)
	private String title;

	@Column(name = "total_amount", nullable = false, precision = 19, scale = 2)
	private BigDecimal totalAmount;

	@Column(nullable = false, length = 3)
	private String currency;

	@Column(name = "expense_date", nullable = false)
	private LocalDate date;

	@Column(name = "paid_by", nullable = false)
	private UUID paidBy;

	@Column(name = "recorded_by", nullable = false)
	private UUID recordedBy;

	@Enumerated(EnumType.STRING)
	@Column(name = "split_strategy", nullable = false)
	private SplitStrategy splitStrategy;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private ExpenseStatus status;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "expense_shares", joinColumns = @JoinColumn(name = "expense_id"))
	@OrderColumn(name = "position")
	private List<StoredShare> shares;

	@OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
	@JoinColumn(name = "expense_id", nullable = false)
	@OrderBy("revisionNo ASC")
	private List<ExpenseRevision> revisions = new ArrayList<>();

	// Modeled as a 0..1 @OneToMany (enforced by UNIQUE(expense_id) in V305) rather than
	// @OneToOne(mappedBy) so Hibernate never emits a LEFT OUTER JOIN inside
	// PESSIMISTIC_WRITE
	// queries, which PostgreSQL rejects.
	@OneToMany(mappedBy = "expense", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
	private List<PendingExpenseChange> pendingChanges = new ArrayList<>();

	protected Expense() {
	}

	/**
	 * Phase 1 of recording an expense: validates all rules that do not need group facts
	 * (NO_PARTICIPANTS, distinct participants, RECORDER_NOT_PARTICIPANT R18,
	 * AMOUNT_NOT_POSITIVE R1, SHARES_NOT_TOTAL R4) and creates a {@code PENDING} expense
	 * awaiting {@code expense.group-facts}.
	 */
	public static Expense stageNew(GroupId groupId, ExpenseTitle title, UserId paidBy, UserId recordedBy,
			Money totalAmount, LocalDate date, List<ExpenseShare> shares, SplitStrategy splitStrategy, Instant now) {
		requireValidLocalVersion(recordedBy, totalAmount, shares);

		Expense expense = new Expense();
		expense.id = UUID.randomUUID();
		expense.groupId = groupId.value();
		expense.title = title.value();
		expense.totalAmount = totalAmount.amount();
		expense.currency = totalAmount.currency().getCurrencyCode();
		expense.date = date;
		expense.paidBy = paidBy.value();
		expense.recordedBy = recordedBy.value();
		expense.splitStrategy = splitStrategy;
		expense.status = ExpenseStatus.PENDING;
		expense.createdAt = now;
		expense.shares = new ArrayList<>(shares.stream().map(StoredShare::new).toList());
		return expense;
	}

	/**
	 * Phase 2 of recording an expense: applies {@link GroupFacts} to a {@code PENDING}
	 * expense. Late or duplicate replies after confirmation, rejection or timeout are
	 * ignored.
	 */
	public RecordOutcome applyGroupFactsForRecord(GroupFacts facts, Instant now) {
		if (status != ExpenseStatus.PENDING) {
			return new RecordIgnored();
		}
		ErrorCode violation = checkRecordFacts(facts);
		if (violation != null) {
			status = ExpenseStatus.REJECTED;
			return new RecordRejected(expenseId(), groupId(), title(), recordedBy(), violation);
		}
		status = ExpenseStatus.ACTIVE;
		return new RecordConfirmed(
				new ExpenseRecorded(expenseId(), groupId(), paidBy(), recordedBy(), totalAmount(), shares(), now));
	}

	/**
	 * Phase 1 of correcting an expense (J5): validates local state (confirmed, not
	 * removed, no pending change) and the new version's local rules (including R18
	 * against the original recorder), then stages a {@link PendingExpenseChange} leaving
	 * the confirmed expense intact until group confirms.
	 */
	public PendingExpenseChange stageCorrection(ExpenseTitle newTitle, UserId newPaidBy, Money newTotalAmount,
			LocalDate newDate, List<ExpenseShare> newShares, SplitStrategy newSplitStrategy, String reason,
			UserId actor, Instant now) {
		requireStageableForChange();
		requireValidLocalVersion(recordedBy(), newTotalAmount, newShares);
		PendingExpenseChange change = PendingExpenseChange.forCorrection(this, UUID.randomUUID(), actor, now, newTitle,
				newTotalAmount, newDate, newPaidBy, newShares, newSplitStrategy, reason);
		this.pendingChanges.add(change);
		return change;
	}

	/**
	 * Phase 1 of removing an expense (J6): validates local state (confirmed, not removed,
	 * no pending change) and stages a {@link PendingExpenseChange} leaving the expense
	 * intact until group confirms.
	 */
	public PendingExpenseChange stageRemoval(UserId actor, Instant now) {
		requireStageableForChange();
		PendingExpenseChange change = PendingExpenseChange.forRemoval(this, UUID.randomUUID(), actor, now);
		this.pendingChanges.add(change);
		return change;
	}

	/**
	 * Phase 2 of correcting or removing an expense: applies {@link GroupFacts} to the
	 * matching staged {@link PendingExpenseChange}. Late replies after rejection or
	 * timeout are ignored.
	 */
	public PendingChangeOutcome applyGroupFactsForPendingChange(UUID bookingReference, GroupFacts facts, Instant now) {
		PendingExpenseChange change = currentPendingChange();
		if (change == null || !change.id().equals(bookingReference)) {
			return new ChangeIgnored();
		}
		ErrorCode violation = checkPendingChangeFacts(change, facts);
		if (violation != null) {
			pendingChanges.clear();
			ExpenseTitle rejectedTitle = change.changeType() == PendingChangeType.CORRECT ? change.newTitle() : title();
			return new ChangeRejected(expenseId(), groupId(), change.id(), change.changeType(), rejectedTitle,
					change.actor(), violation);
		}
		if (change.changeType() == PendingChangeType.CORRECT) {
			List<ExpenseShare> oldShares = shares();
			Money oldTotal = totalAmount();
			UserId oldPaidBy = paidBy();
			List<ExpenseShare> newShares = change.newShares();
			Money newTotal = change.newTotalAmount();
			UserId newPaidBy = change.newPaidBy();

			ExpenseRevision revision = new ExpenseRevision(change.id(), revisions.size() + 1, title(), oldTotal, date,
					oldPaidBy, splitStrategy, oldShares, change.actor(), now, change.reason().orElse(null));
			ExpenseCorrected event = new ExpenseCorrected(expenseId(), groupId(), revision.id(), change.actor(),
					oldPaidBy, oldTotal, oldShares, newPaidBy, newTotal, newShares, now);
			revisions.add(revision);
			title = change.newTitle().value();
			totalAmount = newTotal.amount();
			date = change.newDate();
			paidBy = newPaidBy.value();
			splitStrategy = change.newSplitStrategy();
			shares = new ArrayList<>(newShares.stream().map(StoredShare::new).toList());
			status = ExpenseStatus.CORRECTED;
			pendingChanges.clear();
			return new CorrectionConfirmed(event);
		}
		ExpenseRemoved event = new ExpenseRemoved(expenseId(), groupId(), change.id(), change.actor(), paidBy(),
				totalAmount(), shares(), now);
		status = ExpenseStatus.REMOVED;
		pendingChanges.clear();
		return new RemovalConfirmed(event);
	}

	/** Expires a {@code PENDING} new expense after the 60 s deadline. */
	public Optional<TimedOutRejection> expirePendingRecord() {
		if (status != ExpenseStatus.PENDING) {
			return Optional.empty();
		}
		status = ExpenseStatus.REJECTED;
		return Optional.of(new TimedOutRejection(expenseId(), groupId(), id, "RECORD", title(), recordedBy()));
	}

	/** Expires a staged correction or removal after the 60 s deadline. */
	public Optional<TimedOutRejection> expirePendingChange(UUID bookingReference) {
		PendingExpenseChange change = currentPendingChange();
		if (change == null || !change.id().equals(bookingReference)) {
			return Optional.empty();
		}
		pendingChanges.clear();
		ExpenseTitle rejectedTitle = change.changeType() == PendingChangeType.CORRECT ? change.newTitle() : title();
		return Optional.of(new TimedOutRejection(expenseId(), groupId(), change.id(), change.changeType().name(),
				rejectedTitle, change.actor()));
	}

	/**
	 * Every person whose active membership must be reported by group when checking a
	 * staged correction: both the current version's payer/participants (for
	 * FORMER_MEMBER_INVOLVED) and the new version's participants (for
	 * PARTICIPANT_NOT_IN_GROUP).
	 */
	public List<UserId> participantsToCheckForCorrection(PendingExpenseChange change) {
		var people = new LinkedHashSet<UserId>();
		people.add(paidBy());
		shares().forEach(share -> people.add(share.participantId()));
		change.newShares().forEach(share -> people.add(share.participantId()));
		return List.copyOf(people);
	}

	/** Current participants of this expense, sent when checking a staged removal. */
	public List<UserId> participantIds() {
		return shares().stream().map(ExpenseShare::participantId).toList();
	}

	private void requireStageableForChange() {
		if (status == ExpenseStatus.PENDING || status == ExpenseStatus.REJECTED) {
			throw new DomainException(ErrorCode.EXPENSE_NOT_FOUND, "Expense not found");
		}
		if (status == ExpenseStatus.REMOVED) {
			throw new DomainException(ErrorCode.EXPENSE_REMOVED, "This expense was removed");
		}
		if (!pendingChanges.isEmpty()) {
			throw new DomainException(ErrorCode.CHANGE_PENDING,
					"A change to this expense is being checked, try again shortly");
		}
	}

	private ErrorCode checkRecordFacts(GroupFacts facts) {
		if (facts.isNotFound()) {
			return ErrorCode.GROUP_NOT_FOUND;
		}
		if (!facts.isActiveMember(recordedBy())) {
			return ErrorCode.NOT_A_MEMBER;
		}
		if (!facts.isOpen()) {
			return ErrorCode.GROUP_NOT_OPEN;
		}
		if (!facts.isActiveMember(paidBy())) {
			return ErrorCode.PAYER_NOT_IN_GROUP;
		}
		for (ExpenseShare share : shares()) {
			if (!facts.isActiveMember(share.participantId())) {
				return ErrorCode.PARTICIPANT_NOT_IN_GROUP;
			}
		}
		return null;
	}

	private ErrorCode checkPendingChangeFacts(PendingExpenseChange change, GroupFacts facts) {
		if (facts.isNotFound()) {
			return ErrorCode.GROUP_NOT_FOUND;
		}
		if (!facts.isActiveMember(change.actor())) {
			return ErrorCode.NOT_A_MEMBER;
		}
		if (!facts.isOpen()) {
			return ErrorCode.GROUP_NOT_OPEN;
		}
		if (status == ExpenseStatus.REMOVED) {
			return ErrorCode.EXPENSE_REMOVED;
		}
		if (!change.actor().equals(recordedBy()) && !change.actor().equals(paidBy()) && !facts.actorIsAdmin()) {
			return ErrorCode.NOT_ALLOWED_TO_CHANGE_EXPENSE;
		}
		boolean formerMemberInvolved = !facts.isActiveMember(paidBy())
				|| shares().stream().anyMatch(share -> !facts.isActiveMember(share.participantId()));
		if (formerMemberInvolved) {
			return ErrorCode.FORMER_MEMBER_INVOLVED;
		}
		if (change.changeType() == PendingChangeType.CORRECT) {
			if (!facts.isActiveMember(change.newPaidBy())) {
				return ErrorCode.PAYER_NOT_IN_GROUP;
			}
			for (ExpenseShare share : change.newShares()) {
				if (!facts.isActiveMember(share.participantId())) {
					return ErrorCode.PARTICIPANT_NOT_IN_GROUP;
				}
			}
		}
		return null;
	}

	private static void requireValidLocalVersion(UserId recordedBy, Money totalAmount, List<ExpenseShare> shares) {
		if (shares.isEmpty()) {
			throw new DomainException(ErrorCode.NO_PARTICIPANTS, "At least one participant is required");
		}
		var participants = new HashSet<UserId>();
		for (ExpenseShare share : shares) {
			if (!participants.add(share.participantId())) {
				throw new DomainException(ErrorCode.NO_PARTICIPANTS, "Participants must be distinct");
			}
		}
		if (!participants.contains(recordedBy)) {
			throw new DomainException(ErrorCode.RECORDER_NOT_PARTICIPANT,
					"The person recording an expense must be one of its participants");
		}
		if (!totalAmount.isPositive()) {
			throw new DomainException(ErrorCode.AMOUNT_NOT_POSITIVE, "Amount must be greater than zero");
		}
		Money sum = shares.stream()
			.map(ExpenseShare::owedShare)
			.reduce(Money.zero(totalAmount.currency()), Money::plus);
		if (!sum.equals(totalAmount)) {
			throw new DomainException(ErrorCode.SHARES_NOT_TOTAL,
					"The shares add up to " + sum.amount() + ", not to " + totalAmount.amount());
		}
	}

	public ExpenseId expenseId() {
		return new ExpenseId(id);
	}

	public GroupId groupId() {
		return new GroupId(groupId);
	}

	public ExpenseTitle title() {
		return new ExpenseTitle(title);
	}

	public Money totalAmount() {
		return new Money(totalAmount, currency());
	}

	public LocalDate date() {
		return date;
	}

	public UserId paidBy() {
		return new UserId(paidBy);
	}

	public UserId recordedBy() {
		return new UserId(recordedBy);
	}

	public SplitStrategy splitStrategy() {
		return splitStrategy;
	}

	public ExpenseStatus status() {
		return status;
	}

	public Instant createdAt() {
		return createdAt;
	}

	public List<ExpenseShare> shares() {
		Currency curr = currency();
		return shares.stream().map(share -> share.toShare(curr)).toList();
	}

	public List<ExpenseRevision> revisions() {
		return List.copyOf(revisions);
	}

	public Optional<PendingExpenseChange> pendingChange() {
		return Optional.ofNullable(currentPendingChange());
	}

	private PendingExpenseChange currentPendingChange() {
		return pendingChanges.isEmpty() ? null : pendingChanges.getFirst();
	}

	private Currency currency() {
		return Currency.getInstance(currency);
	}

}
