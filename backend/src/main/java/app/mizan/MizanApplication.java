package app.mizan;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class MizanApplication {

	public static void main(String[] args) {
		// --mizan.migrate-only: apply the database migrations and exit (the container runs it before the API starts)
		if (DatabaseMigrations.requested(args)) {
			System.exit(DatabaseMigrations.runForExitCode(args));
		}
		SpringApplication.run(MizanApplication.class, args);
	}

}
