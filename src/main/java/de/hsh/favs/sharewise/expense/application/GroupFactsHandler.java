package de.hsh.favs.sharewise.expense.application;

import de.hsh.favs.sharewise.expense.domain.GroupFacts;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.IncomingMessage;
import de.hsh.favs.sharewise.messaging.MessageHandler;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Handles {@code expense.group-facts} replies from the group service (messages.md). Runs
 * inside the library's claim transaction so idempotency, expense state change and
 * outgoing outbox event commit together.
 */
@Component
class GroupFactsHandler implements MessageHandler {

	private final ExpenseService expenses;

	GroupFactsHandler(ExpenseService expenses) {
		this.expenses = expenses;
	}

	@Override
	public String type() {
		return "expense.group-facts";
	}

	@Override
	public void handle(IncomingMessage message) {
		if (message.correlationId() == null || message.correlationId().isBlank()) {
			throw new IllegalArgumentException("expense.group-facts requires correlation-id");
		}
		UUID bookingReference = UUID.fromString(message.correlationId());
		GroupFactsBody body = message.payload(GroupFactsBody.class);
		Set<UserId> activeMembers = body.activeMembers() == null ? Set.of()
				: body.activeMembers().stream().map(UserId::new).collect(Collectors.toSet());
		GroupFacts facts = new GroupFacts(new GroupId(body.groupId()),
				GroupFacts.GroupStatus.valueOf(body.groupStatus()), activeMembers, body.actorIsAdmin());
		expenses.applyGroupFacts(bookingReference, facts);
	}

	private record GroupFactsBody(UUID groupId, String groupStatus, List<UUID> activeMembers, boolean actorIsAdmin) {
	}

}
