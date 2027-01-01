package de.hsh.favs.sharewise.expense;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The ShareWise expense service (port 8083, database {@code sharewise_expense}). Owns
 * expenses, revisions, pending changes and a local read copy of group memberships.
 */
@SpringBootApplication
public class ExpenseApplication {

	public static void main(String[] args) {
		SpringApplication.run(ExpenseApplication.class, args);
	}

}
