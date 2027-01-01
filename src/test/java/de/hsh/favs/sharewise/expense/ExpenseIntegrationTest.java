package de.hsh.favs.sharewise.expense;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * Full service integration test against real Postgres 17 and RabbitMQ 4.1 containers,
 * RSA-signed test JWTs and a controllable {@link MutableClock}. All integration tests
 * share one cached Spring context.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@SpringBootTest(properties = { "sharewise.messaging.relay-interval=100ms", "sharewise.expense.timeout-enabled=false" })
@AutoConfigureMockMvc
@Import({ Containers.class, TestTokens.class, TestClockConfig.class })
public @interface ExpenseIntegrationTest {

}
