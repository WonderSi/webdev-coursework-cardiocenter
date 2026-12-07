package com.medical.cardio.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository

@Repository
internal class PatientArchiveRepository(private val jdbc: JdbcTemplate) {
    fun lockCard(code: String): CardForArchive? = jdbc.query(
        """
        SELECT id, archived_at IS NOT NULL AS archived
        FROM patients WHERE patient_code = ?
        FOR UPDATE
        """.trimIndent(),
        RowMapper { row, _ -> CardForArchive(row.getLong("id"), row.getBoolean("archived")) },
        code,
    ).singleOrNull()

    fun lockExamination(patientId: Long, examinationId: Long): Boolean? = jdbc.query(
        """
        SELECT archived_at IS NOT NULL AS archived
        FROM examinations WHERE patient_id = ? AND id = ?
        FOR UPDATE
        """.trimIndent(),
        RowMapper { row, _ -> row.getBoolean("archived") },
        patientId, examinationId,
    ).singleOrNull()

    fun archiveCard(patientId: Long, editor: String) {
        val written = jdbc.update(
            """
            WITH archived AS (
                UPDATE patients target
                SET archived_at = now(), archived_by = actor.id
                FROM employees actor
                WHERE target.id = ? AND actor.login = ?
                RETURNING target.id, target.archived_at, target.archived_by
            )
            INSERT INTO clinical_changes (patient_id, changed_by, before_values, after_values)
            SELECT id, archived_by, jsonb_build_object('archivedAt', NULL),
                   jsonb_build_object('archivedAt', archived_at)
            FROM archived
            """.trimIndent(),
            patientId, editor,
        )
        check(written == 1) { "Could not record the card archive" }
    }

    fun archiveExamination(examinationId: Long, editor: String) {
        val written = jdbc.update(
            """
            WITH archived AS (
                UPDATE examinations target
                SET archived_at = now(), archived_by = actor.id, revision = target.revision + 1
                FROM employees actor
                WHERE target.id = ? AND actor.login = ?
                RETURNING target.id, target.patient_id, target.archived_at, target.archived_by, target.revision
            )
            INSERT INTO clinical_changes (patient_id, examination_id, changed_by, before_values, after_values)
            SELECT patient_id, id, archived_by, jsonb_build_object('archivedAt', NULL, 'revision', revision - 1),
                   jsonb_build_object('archivedAt', archived_at, 'revision', revision)
            FROM archived
            """.trimIndent(),
            examinationId, editor,
        )
        check(written == 1) { "Could not record the examination archive" }
    }
}

internal data class CardForArchive(val id: Long, val archived: Boolean)
