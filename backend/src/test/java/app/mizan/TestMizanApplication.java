package app.mizan;

import org.springframework.boot.SpringApplication;

public class TestMizanApplication {

	public static void main(String[] args) {
		SpringApplication.from(MizanApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
