package de.hsh.favs.sharewise.expense.application;

import de.hsh.favs.sharewise.expense.api.ExpenseId;
import de.hsh.favs.sharewise.expense.domain.ExpenseTitle;
import de.hsh.favs.sharewise.expense.domain.SplitEntry;
import de.hsh.favs.sharewise.expense.domain.SplitStrategy;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.Money;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.time.LocalDate;
import java.util.List;

/**
 * Everything needed to stage a correction of an expense: the new version, typed like a
 * recording, and an optional reason shown in the revision history.
 */
public record CorrectExpenseCommand(GroupId groupId, ExpenseId expenseId, UserId caller, ExpenseTitle title,
		Money totalAmount, LocalDate date, UserId paidBy, List<SplitEntry> participants, SplitStrategy splitStrategy,
		String reason) {

}
