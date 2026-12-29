package de.hsh.favs.sharewise.expense.api;

import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.time.Instant;
import java.util.List;

/** Confirmed new expense produced when group facts satisfy all recording rules. */
public record ExpenseRecorded(ExpenseId expenseId, GroupId groupId, UserId paidBy, UserId recordedBy, Money totalAmount,
		List<ExpenseShare> shares, Instant occurredAt) {

	public ExpenseRecorded {
		shares = List.copyOf(shares);
	}

}
