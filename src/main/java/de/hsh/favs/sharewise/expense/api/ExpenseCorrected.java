package de.hsh.favs.sharewise.expense.api;

import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Confirmed expense correction carrying both the replaced and new versions (R7). */
public record ExpenseCorrected(ExpenseId expenseId, GroupId groupId, UUID revisionId, UserId correctedBy,
		UserId previousPaidBy, Money previousTotalAmount, List<ExpenseShare> previousShares, UserId paidBy,
		Money totalAmount, List<ExpenseShare> shares, Instant occurredAt) {

	public ExpenseCorrected {
		previousShares = List.copyOf(previousShares);
		shares = List.copyOf(shares);
	}

}
