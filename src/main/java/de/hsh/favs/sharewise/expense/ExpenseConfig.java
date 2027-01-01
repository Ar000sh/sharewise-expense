package de.hsh.favs.sharewise.expense;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Infrastructure beans for the expense service: UTC clock and scheduled timeout sweep.
 */
@Configuration(proxyBeanMethods = false)
class ExpenseConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableScheduling
	@ConditionalOnProperty(name = "sharewise.expense.timeout-enabled", matchIfMissing = true)
	static class TimeoutScheduleConfig {

	}

}
