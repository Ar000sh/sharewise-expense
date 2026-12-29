package de.hsh.favs.sharewise.expense.application;

import de.hsh.favs.sharewise.expense.persistence.MembershipCopyRepository;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.IncomingMessage;
import de.hsh.favs.sharewise.messaging.MessageHandler;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Feeds the local membership read copy from {@code group.member-left} (messages.md). */
@Component
class MemberLeftHandler implements MessageHandler {

	private final MembershipCopyRepository memberships;

	MemberLeftHandler(MembershipCopyRepository memberships) {
		this.memberships = memberships;
	}

	@Override
	public String type() {
		return "group.member-left";
	}

	@Override
	public void handle(IncomingMessage message) {
		MemberLeftBody body = message.payload(MemberLeftBody.class);
		memberships.recordMembership(new GroupId(body.groupId()), body.groupName(), new UserId(body.userId()), false,
				message.occurredAt());
	}

	private record MemberLeftBody(UUID groupId, String groupName, UUID userId) {
	}

}
