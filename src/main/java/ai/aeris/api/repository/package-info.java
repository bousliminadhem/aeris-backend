/**
 * Persistence boundaries: CareRepository (SQL, actor resolution, audit/notify/event helpers) and EvidenceStore (private file storage). This is the only package allowed to touch JdbcTemplate or the filesystem.
 */
package ai.aeris.api.repository;
