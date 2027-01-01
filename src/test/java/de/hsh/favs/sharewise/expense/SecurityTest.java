package de.hsh.favs.sharewise.expense;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.hsh.favs.sharewise.expense.shared.UserId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifies resource-server JWT validation, 401 problem+json and public health endpoint.
 */
@ExpenseIntegrationTest
class SecurityTest {

	@Autowired
	MockMvc mvc;

	@Test
	void actuatorHealthIsPublic() throws Exception {
		mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
	}

	@Test
	void missingTokenAnswers401WithUnauthenticatedCode() throws Exception {
		mvc.perform(get("/groups/{id}/expenses", UUID.randomUUID()))
			.andExpect(status().isUnauthorized())
			.andExpect(content().contentTypeCompatibleWith("application/problem+json"))
			.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
	}

	@Test
	void wrongSignatureAnswers401() throws Exception {
		mvc.perform(get("/groups/{id}/expenses", UUID.randomUUID()).header("Authorization",
				TestTokens.bearerSignedByWrongKey(new UserId(UUID.randomUUID()))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
	}

	@Test
	void nonUuidSubjectAnswers401() throws Exception {
		mvc.perform(get("/groups/{id}/expenses", UUID.randomUUID()).header("Authorization",
				TestTokens.bearerWithSubject("not-a-uuid")))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
	}

}
