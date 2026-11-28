# Cardiac-risk simulation

## Synthetic demo when the model is unavailable

The doctor encounter's Cardiac risk panel offers two synthetic examples: `ELEVATED` and `LOWER`. They are stored through the existing immutable `ai_job` / `ai_result` path with model version `SIMULATED-HEART-RISK-v1`. The fixture does not call or imitate the cardiac-risk model: its score and tabular values are fixed demo content. The UI labels the score and input table as synthetic and never loads fixture inputs into the patient form.

The assistant encounter context includes the latest completed assessment and a citation labelled `SIMULATED cardiac-risk demo` for these fixtures. The assistant is instructed to describe them only as fabricated demo data, never as a patient's assessment or evidence. Real completed assessments keep their ordinary citation label.

Simulation is disabled by default. For a local demo, set `AERIS_HEART_SIMULATION_ENABLED=true` and restart the backend. Then open an assigned encounter's Cardiac risk panel and choose a demo preset. The API is:

```http
POST /api/v1/doctor/me/encounters/{encounterId}/heart-risk/simulation
Authorization: Bearer <doctor token>
Content-Type: application/json

{"preset":"ELEVATED"}
```

Use `LOWER` for the other preset. Only an assigned doctor may create a fixture. Keep the flag off outside local demonstrations; simulated scores are not clinical estimates.
