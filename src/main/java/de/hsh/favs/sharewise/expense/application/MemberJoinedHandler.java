package de.hsh.favs.sharewise.expense.application;

import de.hsh.favs.sharewise.expense.persistence.MembershipCopyRepository;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.IncomingMessage;
import de.hsh.favs.sharewise.messaging.MessageHandler;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Feeds the local membership read copy from {@code group.member-joined} (messages.md).
 */
@Component
class MemberJoinedHandler implements MessageHandler {

	private final MembershipCopyRepository memberships;

	MemberJoinedHandler(MembershipCopyRepository memberships) {
		this.memberships = memberships;
	}

	@Override
	public String type() {
		return "group.member-joined";
	}

	@Override
	public void handle(IncomingMessage message) {
		MemberJoinedBody body = message.payload(MemberJoinedBody.class);
		memberships.recordMembership(new GroupId(body.groupId()), body.groupName(), new UserId(body.userId()), true,
				message.occurredAt());
	}

	private record MemberJoinedBody(UUID groupId, String groupName, UUID userId) {
	}

}
