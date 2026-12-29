package de.hsh.favs.sharewise.expense.application;

import de.hsh.favs.sharewise.expense.persistence.MembershipCopyRepository;
import de.hsh.favs.sharewise.expense.shared.GroupId;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.IncomingMessage;
import de.hsh.favs.sharewise.messaging.MessageHandler;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Feeds the local membership read copy from {@code group.created} (messages.md). */
@Component
class GroupCreatedHandler implements MessageHandler {

	private final MembershipCopyRepository memberships;

	GroupCreatedHandler(MembershipCopyRepository memberships) {
		this.memberships = memberships;
	}

	@Override
	public String type() {
		return "group.created";
	}

	@Override
	public void handle(IncomingMessage message) {
		GroupCreatedBody body = message.payload(GroupCreatedBody.class);
		GroupId groupId = new GroupId(body.groupId());
		memberships.recordGroup(groupId, body.groupName(), message.occurredAt());
		if (body.creator() != null) {
			memberships.recordMembership(groupId, body.groupName(), new UserId(body.creator()), true,
					message.occurredAt());
		}
	}

	private record GroupCreatedBody(UUID groupId, String groupName, UUID creator) {
	}

}
