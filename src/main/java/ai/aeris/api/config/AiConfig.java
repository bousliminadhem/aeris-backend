package ai.aeris.api.config;

import org.springframework.context.annotation.Configuration;

/**
 * AI configuration for the grounded assistant. The Groq/OpenAI-compatible chat
 * client lives in {@link ai.aeris.api.service.LlmService}; this configuration
 * class is the seam where a Spring AI {@code ChatClient} (pointed at
 * {@code aeris.llm.*}) would be wired once Spring AI is on the classpath.
 */
@Configuration
public class AiConfig {
}