package de.hsh.favs.sharewise.expense.api;

import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Confirmed soft removal of an expense carrying the version that counted until now (R8).
 */
public record ExpenseRemoved(ExpenseId expenseId, GroupId groupId, UUID removalId, UserId removedBy, UserId paidBy,
		Money totalAmount, List<ExpenseShare> shares, Instant occurredAt) {

	public ExpenseRemoved {
		shares = List.copyOf(shares);
	}

}
