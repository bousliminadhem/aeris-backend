package ai.aeris.api.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI contract exposed at {@code /v3/api-docs} with Swagger UI at
 * {@code /swagger-ui.html}.
 *
 * <p>The bearer scheme is declared once here; endpoints inherit it globally and
 * the two public auth groups override it with {@code @SecurityRequirements}.
 * Swagger UI is enabled only for local development: the API binds to loopback
 * and carries synthetic data only.
 */
@Configuration
public class OpenApiConfig {

  public static final String BEARER = "bearerAuth";

  @Bean
  OpenAPI aerisOpenApi() {
    return new OpenAPI()
        .info(new Info()
            .title("AERIS — Acute Respiratory Triage API")
            .version("1.0.0")
            .description("""
                System of record for the AERIS respiratory triage platform (research prototype).

                **Trust model.** The browser never calls this API directly: the Next.js BFF holds \
                tokens in HttpOnly cookies and forwards only allowlisted paths. Authorization is a \
                path-level role gate plus an object-scope re-check on every request; out-of-scope \
                objects return a non-disclosing 404.

                **Roles.** DOCTOR, PATIENT, NURSE, ADMIN (one role per account).

                **Errors.** `{ "error": string }`; validation failures add a `fields` array.

                **Assistant.** Grounded answers cite `S1…Sn` sources; missing model configuration \
                returns 503 and never a fabricated answer.

                All records are synthetic. Not a clinical device.
                """)
            .contact(new Contact().name("AERIS engineering").url("https://github.com/ChedyKorbi/Aeris_ProjetFed_Backend"))
            .license(new License().name("Research prototype — synthetic data only")))
        .servers(List.of(
            new Server().url("/").description("Current Host (Same Origin)"),
            new Server().url("http://127.0.0.1:8088").description("Local API (127.0.0.1)"),
            new Server().url("http://localhost:8088").description("Local API (localhost)"),
            new Server().url("http://127.0.0.1:3001/api/demo").description("Through the frontend BFF proxy")))
        .components(new Components().addSecuritySchemes(BEARER,
            new SecurityScheme()
                .name(BEARER)
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("JWT")
                .description("Paste the access token returned by POST /api/v1/auth/login.")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER))
        .tags(List.of(
            new Tag().name("01 · Authentication & account").description("Login, registration, tokens, profile, password, avatars"),
            new Tag().name("02 · Doctor — encounters").description("Clinical encounters, notes, vitals, reassignment"),
            new Tag().name("03 · Doctor — diagnoses & prescriptions").description("Clinical decisions, signing and release"),
            new Tag().name("04 · Doctor — availability").description("Weekly rules, unavailability periods, calendar slots"),
            new Tag().name("05 · Scheduling").description("Doctor and patient appointments"),
            new Tag().name("06 · Doctor — patients & documents").description("Roster, fiche, PDFs, media"),
            new Tag().name("07 · Patient portal").description("Records, care team, health log, symptom guide, refills, notifications, context"),
            new Tag().name("08 · Care discovery").description("Published doctor directory and details"),
            new Tag().name("09 · Nurse").description("Nursing intake, vitals and media"),
            new Tag().name("10 · Administrator").description("Provisioning, audit export, specialties"),
            new Tag().name("11 · Grounded assistant").description("Grounded LLM answers with citations"),
            new Tag().name("12 · Notifications & digest").description("Notification inbox and doctor digest"),
            new Tag().name("13 · Development tools").description("Local outbox for password reset (ADMIN only, dev-tools flag)"),
            new Tag().name("14 · Clinical templates").description("Reusable note templates, personal or shared"),
            new Tag().name("15 · Guideline corpus (NLP / RAG)").description("Curated guideline documents, chunk storage and note entity extraction (worker write path)")));
  }
}
