package ai.aeris.api.security;

import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import com.nimbusds.jose.jwk.source.ImmutableSecret;

@Configuration
public class SecurityConfig {
  @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

  @Bean SecretKey jwtKey(@Value("${aeris.jwt.secret}") String secret) {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32)
      throw new IllegalStateException("AERIS_JWT_SECRET must be at least 32 random bytes");
    return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }

  @Bean JwtEncoder jwtEncoder(SecretKey key) { return new NimbusJwtEncoder(new ImmutableSecret<>(key)); }
  @Bean JwtDecoder jwtDecoder(SecretKey key) { var decoder=NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("aeris-api"));return decoder; }

  @Bean
  CorsConfigurationSource corsConfigurationSource() {
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOriginPatterns(List.of("http://localhost:*", "http://127.0.0.1:*"));
    config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    config.setAllowedHeaders(List.of("*"));
    config.setAllowCredentials(true);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", config);
    return source;
  }

  @Bean SecurityFilterChain security(HttpSecurity http, JdbcTemplate db) throws Exception {
    return http.csrf(csrf -> csrf.disable()) // Bearer token only. Browser CSRF is enforced at the Next BFF boundary.
        .cors(cors -> cors.configurationSource(corsConfigurationSource()))
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(token -> {
          List<java.util.Map<String,Object>> rows = db.queryForList("select email,role,token_version from app_user where id=? and active=true", Long.parseLong(token.getSubject()));
          if (rows.size()!=1) throw new BadCredentialsException("Account unavailable");
          var row=rows.get(0);
          if (!row.get("email").equals(token.getClaimAsString("email")) || !row.get("role").equals(token.getClaimAsString("role")) || ((Number)row.get("token_version")).longValue()!=((Number)token.getClaim("ver")).longValue())
            throw new BadCredentialsException("Session no longer valid");
          return new JwtAuthenticationToken(token, List.of(new SimpleGrantedAuthority("ROLE_"+row.get("role"))), (String)row.get("email"));
        })))
        .authorizeHttpRequests(auth -> auth
    .requestMatchers("/actuator/health", "/error", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
.requestMatchers("/api/v1/admin/guidelines/export").permitAll()
    .requestMatchers("/api/v1/auth/login", "/api/v1/auth/register", "/api/v1/auth/refresh", "/api/v1/auth/logout").permitAll()
    .requestMatchers("/api/v1/account/me/**", "/api/v1/account/avatar/*", "/api/v1/account/password").authenticated()
    .requestMatchers("/api/v1/account/password-reset", "/api/v1/account/password-confirm").permitAll()
            .requestMatchers(HttpMethod.GET, "/api/v1/doctors/**").hasAnyRole("PATIENT", "DOCTOR")
            .requestMatchers("/api/v1/patient/**").hasRole("PATIENT")
            .requestMatchers("/api/v1/doctor/**").hasRole("DOCTOR")
            .requestMatchers("/api/v1/nurse/**").hasRole("NURSE")
            .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
    .requestMatchers("/api/v1/dev/**").hasRole("ADMIN")
            .anyRequest().denyAll())
        .build();
  }
}
