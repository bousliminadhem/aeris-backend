# Lung-sound synthetic demo

Set `AERIS_AUDIO_SIMULATION_ENABLED=true` and restart the backend to enable synthetic findings. In an assigned doctor encounter, open **Audio**, attach an `AUSCULTATION` recording, then choose one of the example buttons on that recording: `WHEEZES`, `CRACKLES`, or `CLEAR`. The audio file is stored as usual, but the simulation never reads or sends its contents to a model.

The fixture is stored as a completed immutable `ai_job` / `ai_result` under `SIMULATED-AUDIO-v1`. It appears in the encounter chart and assistant context with a `SIMULATED lung-sound demo findings` citation. The panel and assistant identify it as synthetic demo data. `VOICE` recordings cannot use the demo. A pending/completed result cannot be overwritten; failed jobs can be replaced with a new fixture.

Endpoint:

```http
POST /api/v1/doctor/me/encounters/{encounterId}/audio/{audioId}/simulation
Authorization: Bearer <doctor token>
Content-Type: application/json

{"preset":"WHEEZES"}
```

Valid presets: `WHEEZES`, `CRACKLES`, `CLEAR`. Keep the feature flag off outside local interface and assistant-citation demos; these examples are not clinical findings.
