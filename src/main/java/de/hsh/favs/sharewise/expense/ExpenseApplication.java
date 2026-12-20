package de.hsh.favs.sharewise.expense;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The ShareWise expense service. Until the expense module of the modulith is moved in it
 * holds only the set-up of the service template (docs/MOVING.md).
 */
@SpringBootApplication
public class ExpenseApplication {

	public static void main(String[] args) {
		SpringApplication.run(ExpenseApplication.class, args);
	}

}
