# Aeris API — synthetic research demo

> **Repository:** https://github.com/ChedyKorbi/Aeris_ProjetFed_Backend  ·  Frontend: https://github.com/ChedyKorbi/Aeris_ProjetFed_Frontend  ·  AI (audio): https://github.com/ChedyKorbi/Aeris_ProjetFed_AI_Audio  ·  AI (vision, chest X-ray): https://github.com/jemliamine10/Aeris_ProjetFed_AI_Vision

Spring Boot 4.1.1 / Java 17 / MySQL 8.4 (WAMP) / Flyway / JDBC. No Docker.
Synthetic data only — this is a research prototype, not a clinical device.

## Documentation

| Document | Contents |
|---|---|
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Layers, packages, request lifecycle, security model, data model, ADRs, conventions |
| [`docs/FEATURES.md`](docs/FEATURES.md) | Complete endpoint/feature inventory per actor, with behaviour |
| [`docs/SEEDING.md`](docs/SEEDING.md) | Full local setup, Flyway seed map, demo accounts, reset and troubleshooting |
| [`openapi.yaml`](openapi.yaml) | Hand-maintained API contract |
| [`load-smoke.ps1`](load-smoke.ps1) | Local request-pacing probe (p50/p95/max) |

## Quick start

```powershell
# 1) one-time: database, restricted user, ignored credentials
powershell -File .\setup-wamp.ps1

# 2) run (Flyway creates and seeds the schema on first boot)
. .\local-env.ps1
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run        # http://127.0.0.1:8088

# 3) frontend (separate repo)
cd ..\web
npm ci
npm run dev -- -p 3001 -H 127.0.0.1
```

Demo passwords live only in the gitignored `local-env.ps1`; see
[`docs/SEEDING.md`](docs/SEEDING.md) for the account table.

## Package layout

```
ai.aeris.api
├── bootstrap   startup-only work (demo password materialisation)
├── common      error advice, JSON
├── controller  HTTP adapters (23 controllers)
├── dto         request records per domain
├── domain      clinical rules (pure Java)
├── repository  SQL + private file storage
├── security    JWT filter chain, login throttle
└── service     availability, charts, grounded context, LLM, PDF
```

Dependency direction: `controller → service → repository → MySQL`, with
`domain` and `dto` as leaf packages. See `docs/ARCHITECTURE.md §3`.

## Security posture (prototype)

Short-lived signed JWTs, hashed rotating refresh tokens, BCrypt(12), role gates
against current database state, object-scope re-checks (non-disclosing 404),
per-email login throttling, enumeration-safe password reset with single-use
codes, and a same-origin BFF. **Not** production-hardened: MFA, email
verification, OIDC, key rotation, threat-model testing and a real secret manager
remain before any real-patient use. Keep everything on loopback.
