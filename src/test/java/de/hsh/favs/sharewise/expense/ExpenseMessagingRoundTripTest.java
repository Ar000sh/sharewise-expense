package de.hsh.favs.sharewise.expense;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.hsh.favs.sharewise.expense.application.ExpenseService;
import de.hsh.favs.sharewise.expense.persistence.ExpenseRepository;
import de.hsh.favs.sharewise.expense.shared.UserId;
import de.hsh.favs.sharewise.messaging.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end integration tests of {@code sharewise-expense} against real Postgres 17 and
 * RabbitMQ 4.1 containers: HTTP endpoints, read copy fed by group events, command + reply
 * with simulated group, wire JSON shapes matching {@code messages.md}, concurrency
 * ({@code CHANGE_PENDING}), 60 s timeout vs late reply, and duplicate delivery.
 */
@ExpenseIntegrationTest
class ExpenseMessagingRoundTripTest {

	private static final String TEST_GROUP_COMMANDS_QUEUE = "test.group.commands";

	private static final String TEST_EXPENSE_EVENTS_QUEUE = "test.expense.events";

	@Autowired
	MockMvc mvc;

	@Autowired
	RabbitTemplate rabbit;

	@Autowired
	AmqpAdmin admin;

	@Autowired
	JsonMapper json;

	@Autowired
	ExpenseService expenseService;

	@Autowired
	ExpenseRepository expenseRepository;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	MutableClock clock;

	@BeforeEach
	void setUpQueues() {
		clock.reset();
		expenseRepository.deleteAll();
		jdbc.update("DELETE FROM outbox");
		jdbc.update("DELETE FROM processed_messages");
		jdbc.update("DELETE FROM expense_known_members");
		jdbc.update("DELETE FROM expense_known_groups");
		Queue groupCommands = new Queue(TEST_GROUP_COMMANDS_QUEUE, false);
		admin.declareQueue(groupCommands);
		admin.declareBinding(
				BindingBuilder.bind(groupCommands).to(new DirectExchange("sharewise.commands")).with("group"));
		admin.purgeQueue(TEST_GROUP_COMMANDS_QUEUE, false);

		Queue expenseEvents = new Queue(TEST_EXPENSE_EVENTS_QUEUE, false);
		admin.declareQueue(expenseEvents);
		admin.declareBinding(
				BindingBuilder.bind(expenseEvents).to(new TopicExchange("sharewise.events")).with("expense.#"));
		admin.purgeQueue(TEST_EXPENSE_EVENTS_QUEUE, false);
	}

	@Test
	void fullRecordCorrectRemoveLifecycleAcrossRealRabbitMq() throws Exception {
		UUID groupId = UUID.randomUUID();
		UserId alice = new UserId(UUID.randomUUID());
		UserId bob = new UserId(UUID.randomUUID());
		UserId carol = new UserId(UUID.randomUUID());
		UserId outsider = new UserId(UUID.randomUUID());

		// 1. Before group events arrive, GET returns 404 GROUP_NOT_FOUND
		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));

		// 2. Group events populate the local read copy
		publishEvent("group.created",
				Map.of("groupId", groupId, "groupName", "Mallorca 2027", "creator", alice.value()), clock.instant());
		publishEvent("group.member-joined", Map.of("groupId", groupId, "groupName", "Mallorca 2027", "userId",
				bob.value(), "role", "MEMBER", "invitedBy", alice.value()), clock.instant().plusSeconds(1));
		publishEvent("group.member-joined", Map.of("groupId", groupId, "groupName", "Mallorca 2027", "userId",
				carol.value(), "role", "MEMBER", "invitedBy", alice.value()), clock.instant().plusSeconds(2));

		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(bob)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0)));

		// Non-member gets 403 NOT_A_MEMBER
		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(outsider)))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("NOT_A_MEMBER"));

		// 3. POST /expenses -> 202 Accepted { id }, hidden from GET while PENDING
		String recordBody = json.writeValueAsString(
				Map.of("title", "Dinner", "totalAmount", "180.00", "date", "2027-06-02", "paidBy", bob.value(),
						"splitStrategy", "EQUAL", "participants", List.of(Map.of("participantId", alice.value()),
								Map.of("participantId", bob.value()), Map.of("participantId", carol.value()))));
		String postResponse = mvc
			.perform(post("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(bob))
				.contentType(APPLICATION_JSON)
				.content(recordBody))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.id").isNotEmpty())
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID expenseId = UUID.fromString(json.readTree(postResponse).get("id").asString());

		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(bob)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));

		// CheckExpense command arrives on group's command queue with messages.md contract
		Message checkRecord = receive(TEST_GROUP_COMMANDS_QUEUE);
		assertThat(header(checkRecord, MessageHeaders.MESSAGE_TYPE)).isEqualTo("group.check-expense");
		assertThat(header(checkRecord, MessageHeaders.CORRELATION_ID)).isEqualTo(expenseId.toString());
		JsonNode checkRecordJson = body(checkRecord);
		assertThat(checkRecordJson.get("groupId").asString()).isEqualTo(groupId.toString());
		assertThat(checkRecordJson.get("bookingReference").asString()).isEqualTo(expenseId.toString());
		assertThat(checkRecordJson.get("change").asString()).isEqualTo("RECORD");
		assertThat(checkRecordJson.get("actor").asString()).isEqualTo(bob.value().toString());

		// Group replies expense.group-facts (twice with same messageId to also verify
		// dedupe)
		UUID replyMessageId = UUID.randomUUID();
		Map<String, Object> openFacts = Map.of("groupId", groupId, "groupStatus", "OPEN", "activeMembers",
				List.of(alice.value(), bob.value(), carol.value()), "actorIsAdmin", false);
		sendGroupFacts(replyMessageId, expenseId.toString(), openFacts);
		sendGroupFacts(replyMessageId, expenseId.toString(), openFacts);

		// Expense becomes ACTIVE in GET and expense.recorded arrives on sharewise.events
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].id").value(expenseId.toString()))
				.andExpect(jsonPath("$[0].title").value("Dinner"))
				.andExpect(jsonPath("$[0].status").value("ACTIVE")));

		Message recordedMsg = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(recordedMsg, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.recorded");
		JsonNode recordedJson = body(recordedMsg);
		assertThat(recordedJson.get("expenseId").asString()).isEqualTo(expenseId.toString());
		assertThat(recordedJson.get("groupName").asString()).isEqualTo("Mallorca 2027");
		assertThat(recordedJson.get("totalAmount").get("amount").asString()).isEqualTo("180.00");
		assertThat(recordedJson.get("totalAmount").get("currency").asString()).isEqualTo("EUR");
		assertThat(recordedJson.get("shares").size()).isEqualTo(3);

		// 4. PUT /expenses/{id} -> 202, concurrent DELETE rejected 409 CHANGE_PENDING,
		// old version stays visible
		String correctBody = json.writeValueAsString(Map.of("title", "Farewell Dinner", "totalAmount", "200.00", "date",
				"2027-06-02", "paidBy", alice.value(), "splitStrategy", "EXACT", "reason", "Receipt was 200",
				"participants", List.of(Map.of("participantId", alice.value(), "value", "100.00"),
						Map.of("participantId", bob.value(), "value", "100.00"))));
		mvc.perform(
				put("/groups/{g}/expenses/{e}", groupId, expenseId).header("Authorization", TestTokens.bearer(alice))
					.contentType(APPLICATION_JSON)
					.content(correctBody))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.id").value(expenseId.toString()));

		// Second change while first is pending fails immediately with 409 CHANGE_PENDING
		mvc.perform(
				delete("/groups/{g}/expenses/{e}", groupId, expenseId).header("Authorization", TestTokens.bearer(bob)))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CHANGE_PENDING"));

		// Current confirmed version still visible unchanged
		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(bob)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].title").value("Dinner"))
			.andExpect(jsonPath("$[0].totalAmount").value("180.00"));

		// CheckExpense for CORRECT includes Carol (old participant) as well as Alice &
		// Bob!
		Message checkCorrect = receive(TEST_GROUP_COMMANDS_QUEUE);
		JsonNode checkCorrectJson = body(checkCorrect);
		UUID revisionId = UUID.fromString(checkCorrectJson.get("bookingReference").asString());
		assertThat(header(checkCorrect, MessageHeaders.CORRELATION_ID)).isEqualTo(revisionId.toString());
		assertThat(checkCorrectJson.get("change").asString()).isEqualTo("CORRECT");
		List<String> checkedPeople = checkCorrectJson.get("participants")
			.valueStream()
			.map(JsonNode::asString)
			.toList();
		assertThat(checkedPeople).contains(alice.value().toString(), bob.value().toString(), carol.value().toString());

		// Admin Alice confirmed -> status CORRECTED + revision + expense.corrected with
		// revisionId == bookingReference
		sendGroupFacts(UUID.randomUUID(), revisionId.toString(), Map.of("groupId", groupId, "groupStatus", "OPEN",
				"activeMembers", List.of(alice.value(), bob.value(), carol.value()), "actorIsAdmin", true));

		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(bob)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].status").value("CORRECTED"))
				.andExpect(jsonPath("$[0].title").value("Farewell Dinner"))
				.andExpect(jsonPath("$[0].revisions.length()").value(1))
				.andExpect(jsonPath("$[0].revisions[0].previous.title").value("Dinner")));

		Message correctedMsg = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(correctedMsg, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.corrected");
		JsonNode correctedJson = body(correctedMsg);
		assertThat(correctedJson.get("revisionId").asString()).isEqualTo(revisionId.toString());
		assertThat(correctedJson.get("previousTotalAmount").get("amount").asString()).isEqualTo("180.00");
		assertThat(correctedJson.get("totalAmount").get("amount").asString()).isEqualTo("200.00");

		// 5. DELETE /expenses/{id} -> 202 -> confirmed -> REMOVED + expense.removed
		mvc.perform(
				delete("/groups/{g}/expenses/{e}", groupId, expenseId).header("Authorization", TestTokens.bearer(bob)))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.id").value(expenseId.toString()));

		Message checkRemove = receive(TEST_GROUP_COMMANDS_QUEUE);
		UUID removalId = UUID.fromString(body(checkRemove).get("bookingReference").asString());
		assertThat(body(checkRemove).get("change").asString()).isEqualTo("REMOVE");

		sendGroupFacts(UUID.randomUUID(), removalId.toString(), openFacts);

		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(bob)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].status").value("REMOVED")));

		Message removedMsg = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(removedMsg, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.removed");
		assertThat(body(removedMsg).get("removalId").asString()).isEqualTo(removalId.toString());

		// Member leaves -> GET returns 403 NOT_A_MEMBER
		publishEvent("group.member-left",
				Map.of("groupId", groupId, "groupName", "Mallorca 2027", "userId", carol.value()),
				clock.instant().plusSeconds(10));
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(carol)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("NOT_A_MEMBER")));
	}

	@Test
	void rejectionOnUnknownGroupUsesNonNullFallbackGroupName() throws Exception {
		UUID fakeGroupId = UUID.randomUUID();
		UserId stranger = new UserId(UUID.randomUUID());

		String body = json.writeValueAsString(
				Map.of("title", "Ghost Lunch", "totalAmount", "15.00", "date", "2027-06-02", "paidBy", stranger.value(),
						"splitStrategy", "EQUAL", "participants", List.of(Map.of("participantId", stranger.value()))));
		String res = mvc
			.perform(post("/groups/{g}/expenses", fakeGroupId).header("Authorization", TestTokens.bearer(stranger))
				.contentType(APPLICATION_JSON)
				.content(body))
			.andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID expenseId = UUID.fromString(json.readTree(res).get("id").asString());

		Message check = receive(TEST_GROUP_COMMANDS_QUEUE);
		assertThat(header(check, MessageHeaders.CORRELATION_ID)).isEqualTo(expenseId.toString());

		sendGroupFacts(UUID.randomUUID(), expenseId.toString(), Map.of("groupId", fakeGroupId, "groupStatus",
				"NOT_FOUND", "activeMembers", List.of(), "actorIsAdmin", false));

		Message rejected = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(rejected, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.rejected");
		JsonNode rejectedJson = body(rejected);
		assertThat(rejectedJson.get("expenseId").asString()).isEqualTo(expenseId.toString());
		assertThat(rejectedJson.get("groupName").asString()).isEqualTo("Unknown group");
		assertThat(rejectedJson.get("title").asString()).isEqualTo("Ghost Lunch");
		assertThat(rejectedJson.get("change").asString()).isEqualTo("RECORD");
		assertThat(rejectedJson.get("reason").asString()).isEqualTo("GROUP_NOT_FOUND");
	}

	@Test
	void timeoutAfter60SecondsPublishesExpenseRejectedAndIgnoresLateReply() throws Exception {
		UUID groupId = UUID.randomUUID();
		UserId alice = new UserId(UUID.randomUUID());
		publishEvent("group.created", Map.of("groupId", groupId, "groupName", "Alps", "creator", alice.value()),
				clock.instant());
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
				.andExpect(status().isOk()));

		String req = json.writeValueAsString(
				Map.of("title", "Lift Pass", "totalAmount", "65.00", "date", "2027-06-02", "paidBy", alice.value(),
						"splitStrategy", "EQUAL", "participants", List.of(Map.of("participantId", alice.value()))));
		String res = mvc
			.perform(post("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice))
				.contentType(APPLICATION_JSON)
				.content(req))
			.andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID expenseId = UUID.fromString(json.readTree(res).get("id").asString());
		receive(TEST_GROUP_COMMANDS_QUEUE); // consume check command

		// Advance clock past 60 s and run timeout sweep
		clock.advance(Duration.ofSeconds(61));
		assertThat(expenseService.expireTimedOutChecks()).isEqualTo(1);

		Message rejected = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(rejected, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.rejected");
		JsonNode rejectedJson = body(rejected);
		assertThat(rejectedJson.get("reason").asString()).isEqualTo("CHECK_TIMED_OUT");
		assertThat(rejectedJson.get("groupName").asString()).isEqualTo("Alps");
		assertThat(rejectedJson.get("title").asString()).isEqualTo("Lift Pass");

		// Late reply arrives afterwards: must be ignored (expense stays hidden, no
		// expense.recorded!)
		sendGroupFacts(UUID.randomUUID(), expenseId.toString(), Map.of("groupId", groupId, "groupStatus", "OPEN",
				"activeMembers", List.of(alice.value()), "actorIsAdmin", true));
		Thread.sleep(400);

		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(0));
		assertThat(rabbit.receive(TEST_EXPENSE_EVENTS_QUEUE, 300)).isNull();
	}

	@Test
	void rejectedAndTimedOutPendingCorrectionLeavesConfirmedExpenseIntact() throws Exception {
		UUID groupId = UUID.randomUUID();
		UserId alice = new UserId(UUID.randomUUID());
		UserId bob = new UserId(UUID.randomUUID());
		publishEvent("group.created", Map.of("groupId", groupId, "groupName", "Rome", "creator", alice.value()),
				clock.instant());
		publishEvent("group.member-joined", Map.of("groupId", groupId, "groupName", "Rome", "userId", bob.value(),
				"role", "MEMBER", "invitedBy", alice.value()), clock.instant().plusSeconds(1));
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
				.andExpect(status().isOk()));

		// Confirm initial expense
		String initial = json.writeValueAsString(Map.of("title", "Pizza", "totalAmount", "40.00", "date", "2027-06-02",
				"paidBy", alice.value(), "splitStrategy", "EQUAL", "participants",
				List.of(Map.of("participantId", alice.value()), Map.of("participantId", bob.value()))));
		String postRes = mvc
			.perform(post("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice))
				.contentType(APPLICATION_JSON)
				.content(initial))
			.andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID expenseId = UUID.fromString(json.readTree(postRes).get("id").asString());
		receive(TEST_GROUP_COMMANDS_QUEUE);
		sendGroupFacts(UUID.randomUUID(), expenseId.toString(), Map.of("groupId", groupId, "groupStatus", "OPEN",
				"activeMembers", List.of(alice.value(), bob.value()), "actorIsAdmin", true));
		receive(TEST_EXPENSE_EVENTS_QUEUE);

		// 1. Stage correction -> group replies CLOSED_FOR_SETTLEMENT -> expense.rejected
		// with new title
		String edit1 = json.writeValueAsString(Map.of("title", "Gelato", "totalAmount", "50.00", "date", "2027-06-02",
				"paidBy", alice.value(), "splitStrategy", "EQUAL", "participants",
				List.of(Map.of("participantId", alice.value()), Map.of("participantId", bob.value()))));
		mvc.perform(
				put("/groups/{g}/expenses/{e}", groupId, expenseId).header("Authorization", TestTokens.bearer(alice))
					.contentType(APPLICATION_JSON)
					.content(edit1))
			.andExpect(status().isAccepted());
		Message checkEdit1 = receive(TEST_GROUP_COMMANDS_QUEUE);
		UUID ref1 = UUID.fromString(body(checkEdit1).get("bookingReference").asString());
		sendGroupFacts(UUID.randomUUID(), ref1.toString(), Map.of("groupId", groupId, "groupStatus",
				"CLOSED_FOR_SETTLEMENT", "activeMembers", List.of(alice.value(), bob.value()), "actorIsAdmin", true));

		Message rejected1 = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(rejected1, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.rejected");
		JsonNode rej1 = body(rejected1);
		assertThat(rej1.get("change").asString()).isEqualTo("CORRECT");
		assertThat(rej1.get("title").asString()).isEqualTo("Gelato");
		assertThat(rej1.get("reason").asString()).isEqualTo("GROUP_NOT_OPEN");
		assertThat(rej1.get("bookingReference").asString()).isEqualTo(ref1.toString());

		// Confirmed expense stayed "Pizza" 40.00 and is free to stage another change
		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].title").value("Pizza"))
			.andExpect(jsonPath("$[0].totalAmount").value("40.00"));

		// 2. Stage removal -> times out after 60 s -> expense.rejected(REMOVE,
		// CHECK_TIMED_OUT)
		mvc.perform(delete("/groups/{g}/expenses/{e}", groupId, expenseId).header("Authorization",
				TestTokens.bearer(alice)))
			.andExpect(status().isAccepted());
		Message checkRemove = receive(TEST_GROUP_COMMANDS_QUEUE);
		UUID ref2 = UUID.fromString(body(checkRemove).get("bookingReference").asString());

		clock.advance(Duration.ofSeconds(61));
		assertThat(expenseService.expireTimedOutChecks()).isEqualTo(1);

		Message rejected2 = receive(TEST_EXPENSE_EVENTS_QUEUE);
		JsonNode rej2 = body(rejected2);
		assertThat(rej2.get("change").asString()).isEqualTo("REMOVE");
		assertThat(rej2.get("title").asString()).isEqualTo("Pizza");
		assertThat(rej2.get("reason").asString()).isEqualTo("CHECK_TIMED_OUT");
		assertThat(rej2.get("bookingReference").asString()).isEqualTo(ref2.toString());

		// Expense is STILL ACTIVE after timed-out removal
		mvc.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].status").value("ACTIVE"));
	}

	@Test
	void confirmationSucceedsWithoutDeadlockingWhenGroupFactsArrivesBeforeGroupCreated() throws Exception {
		UUID groupId = UUID.randomUUID();
		UserId alice = new UserId(UUID.randomUUID());

		String req = json.writeValueAsString(
				Map.of("title", "Early Coffee", "totalAmount", "4.50", "date", "2027-06-02", "paidBy", alice.value(),
						"splitStrategy", "EQUAL", "participants", List.of(Map.of("participantId", alice.value()))));
		String res = mvc
			.perform(post("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice))
				.contentType(APPLICATION_JSON)
				.content(req))
			.andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID expenseId = UUID.fromString(json.readTree(res).get("id").asString());
		receive(TEST_GROUP_COMMANDS_QUEUE);

		// Reply arrives BEFORE group.created populates expense_known_groups: confirms
		// immediately with fallback groupName instead of deadlocking the shared consumer
		// thread.
		sendGroupFacts(UUID.randomUUID(), expenseId.toString(), Map.of("groupId", groupId, "groupStatus", "OPEN",
				"activeMembers", List.of(alice.value()), "actorIsAdmin", true));

		Message recorded = receive(TEST_EXPENSE_EVENTS_QUEUE);
		assertThat(header(recorded, MessageHeaders.MESSAGE_TYPE)).isEqualTo("expense.recorded");
		assertThat(body(recorded).get("groupName").asString()).isEqualTo("Unknown group");

		// group.created arrives immediately afterwards and is not starved on
		// expense.events.
		publishEvent("group.created", Map.of("groupId", groupId, "groupName", "Early Bird", "creator", alice.value()),
				clock.instant());
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> mvc
				.perform(get("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].title").value("Early Coffee")));
	}

	@Test
	void malformedAndLocalInvalidRequestsReturn400And422WithoutSendingCommand() throws Exception {
		UUID groupId = UUID.randomUUID();
		UserId alice = new UserId(UUID.randomUUID());
		UserId bob = new UserId(UUID.randomUUID());

		// EQUAL split with participant value -> 400 BAD_REQUEST
		String equalWithValue = json.writeValueAsString(Map.of("title", "Bad", "totalAmount", "10.00", "date",
				"2027-06-02", "paidBy", alice.value(), "splitStrategy", "EQUAL", "participants",
				List.of(Map.of("participantId", alice.value(), "value", "10.00"))));
		mvc.perform(post("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice))
			.contentType(APPLICATION_JSON)
			.content(equalWithValue))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BAD_REQUEST"));

		// Recorder not in participants (R18) -> immediate 422 RECORDER_NOT_PARTICIPANT
		String notParticipant = json.writeValueAsString(
				Map.of("title", "Not me", "totalAmount", "10.00", "date", "2027-06-02", "paidBy", alice.value(),
						"splitStrategy", "EQUAL", "participants", List.of(Map.of("participantId", bob.value()))));
		mvc.perform(post("/groups/{g}/expenses", groupId).header("Authorization", TestTokens.bearer(alice))
			.contentType(APPLICATION_JSON)
			.content(notParticipant))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("RECORDER_NOT_PARTICIPANT"));

		assertThat(rabbit.receive(TEST_GROUP_COMMANDS_QUEUE, 300)).isNull();
	}

	private void publishEvent(String type, Object payload, Instant occurredAt) {
		Message msg = MessageBuilder.withBody(json.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8))
			.setContentType("application/json")
			.setHeader(MessageHeaders.MESSAGE_ID, UUID.randomUUID().toString())
			.setHeader(MessageHeaders.MESSAGE_TYPE, type)
			.setHeader(MessageHeaders.MESSAGE_VERSION, 1)
			.setHeader(MessageHeaders.OCCURRED_AT, occurredAt.toString())
			.build();
		rabbit.send("sharewise.events", type, msg);
	}

	private void sendGroupFacts(UUID messageId, String correlationId, Object payload) {
		Message msg = MessageBuilder.withBody(json.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8))
			.setContentType("application/json")
			.setHeader(MessageHeaders.MESSAGE_ID, messageId.toString())
			.setHeader(MessageHeaders.MESSAGE_TYPE, "expense.group-facts")
			.setHeader(MessageHeaders.MESSAGE_VERSION, 1)
			.setHeader(MessageHeaders.OCCURRED_AT, clock.instant().toString())
			.setHeader(MessageHeaders.CORRELATION_ID, correlationId)
			.build();
		rabbit.send("sharewise.commands", "expense", msg);
	}

	private Message receive(String queue) {
		Message[] holder = new Message[1];
		await().atMost(Duration.ofSeconds(10)).until(() -> {
			holder[0] = rabbit.receive(queue, 200);
			return holder[0] != null;
		});
		return holder[0];
	}

	private String header(Message message, String name) {
		Object value = message.getMessageProperties().getHeader(name);
		return value == null ? null : value.toString();
	}

	private JsonNode body(Message message) {
		return json.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
	}

}
