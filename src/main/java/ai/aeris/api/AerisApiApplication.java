package ai.aeris.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AerisApiApplication {

	public static void main(String[] args) {
		loadDotEnv();
		SpringApplication.run(AerisApiApplication.class, args);
	}

	private static void loadDotEnv() {
		// Strict profile scoping: never execute in production environments
		String profile = System.getenv("SPRING_PROFILES_ACTIVE");
		if (profile == null) profile = System.getProperty("spring.profiles.active", "default");
		if (profile.toLowerCase().contains("prod")) {
			return;
		}

		java.nio.file.Path[] candidates = new java.nio.file.Path[] {
			java.nio.file.Paths.get(".env"),
			java.nio.file.Paths.get("backend", "Aeris_ProjetFed_Backend", ".env"),
			java.nio.file.Paths.get("..", ".env")
		};
		for (java.nio.file.Path p : candidates) {
			if (java.nio.file.Files.exists(p)) {
				try (java.io.BufferedReader r = java.nio.file.Files.newBufferedReader(p, java.nio.charset.StandardCharsets.UTF_8)) {
					String line;
					while ((line = r.readLine()) != null) {
						line = line.trim();
						if (line.isEmpty() || line.startsWith("#")) continue;
						int idx = line.indexOf('=');
						if (idx > 0) {
							String key = line.substring(0, idx).trim();
							String val = line.substring(idx + 1).trim();
							if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
								val = val.substring(1, val.length() - 1);
							}
							if (System.getProperty(key) == null && System.getenv(key) == null) {
								System.setProperty(key, val);
							}
						}
					}
					break;
				} catch (Exception ignored) {}
			}
		}
	}

}
