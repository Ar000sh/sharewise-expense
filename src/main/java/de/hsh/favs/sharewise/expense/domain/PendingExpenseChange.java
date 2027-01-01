package de.hsh.favs.sharewise.expense.domain;

import de.hsh.favs.sharewise.expense.api.ExpenseShare;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A staged correction or removal waiting for {@code expense.group-facts} (architecture
 * design §4). Child entity of {@link Expense}: the confirmed expense stays visible and
 * counting in balances until group confirms; if rejected or timed out, this row is
 * dropped leaving the expense intact.
 */
@Entity
@Table(name = "pending_expense_changes")
public class PendingExpenseChange {

	@Id
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "expense_id", nullable = false)
	private Expense expense;

	@Enumerated(EnumType.STRING)
	@Column(name = "change_type", nullable = false)
	private PendingChangeType changeType;

	@Column(nullable = false)
	private UUID actor;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "new_title")
	private String newTitle;

	@Column(name = "new_total_amount", precision = 19, scale = 2)
	private BigDecimal newTotalAmount;

	@Column(length = 3)
	private String currency;

	@Column(name = "new_date")
	private LocalDate newDate;

	@Column(name = "new_paid_by")
	private UUID newPaidBy;

	@Enumerated(EnumType.STRING)
	@Column(name = "new_split_strategy")
	private SplitStrategy newSplitStrategy;

	@Column(length = 200)
	private String reason;

	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "pending_expense_change_shares", joinColumns = @JoinColumn(name = "pending_change_id"))
	@OrderColumn(name = "position")
	private List<StoredShare> newShares = new ArrayList<>();

	protected PendingExpenseChange() {
	}

	static PendingExpenseChange forCorrection(Expense expense, UUID bookingReference, UserId actor, Instant now,
			ExpenseTitle newTitle, Money newTotalAmount, LocalDate newDate, UserId newPaidBy,
			List<ExpenseShare> newShares, SplitStrategy newSplitStrategy, String reason) {
		PendingExpenseChange change = new PendingExpenseChange();
		change.id = bookingReference;
		change.expense = expense;
		change.changeType = PendingChangeType.CORRECT;
		change.actor = actor.value();
		change.createdAt = now;
		change.newTitle = newTitle.value();
		change.newTotalAmount = newTotalAmount.amount();
		change.currency = newTotalAmount.currency().getCurrencyCode();
		change.newDate = newDate;
		change.newPaidBy = newPaidBy.value();
		change.newSplitStrategy = newSplitStrategy;
		change.reason = reason;
		change.newShares = new ArrayList<>(newShares.stream().map(StoredShare::new).toList());
		return change;
	}

	static PendingExpenseChange forRemoval(Expense expense, UUID bookingReference, UserId actor, Instant now) {
		PendingExpenseChange change = new PendingExpenseChange();
		change.id = bookingReference;
		change.expense = expense;
		change.changeType = PendingChangeType.REMOVE;
		change.actor = actor.value();
		change.createdAt = now;
		change.newShares = new ArrayList<>();
		return change;
	}

	public UUID id() {
		return id;
	}

	public PendingChangeType changeType() {
		return changeType;
	}

	public UserId actor() {
		return new UserId(actor);
	}

	public Instant createdAt() {
		return createdAt;
	}

	public ExpenseTitle newTitle() {
		return new ExpenseTitle(newTitle);
	}

	public Money newTotalAmount() {
		return new Money(newTotalAmount, currency());
	}

	public LocalDate newDate() {
		return newDate;
	}

	public UserId newPaidBy() {
		return new UserId(newPaidBy);
	}

	public SplitStrategy newSplitStrategy() {
		return newSplitStrategy;
	}

	public Optional<String> reason() {
		return Optional.ofNullable(reason);
	}

	public List<ExpenseShare> newShares() {
		if (currency == null) {
			return List.of();
		}
		Currency curr = currency();
		return newShares.stream().map(share -> share.toShare(curr)).toList();
	}

	private Currency currency() {
		return Currency.getInstance(currency);
	}

}
