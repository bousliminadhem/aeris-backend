package ai.aeris.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AerisApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(AerisApiApplication.class, args);
	}

}
