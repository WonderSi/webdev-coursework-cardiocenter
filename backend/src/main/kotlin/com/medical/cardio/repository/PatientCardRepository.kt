package com.medical.cardio.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository

@Repository
internal class PatientCardRepository(private val jdbc: JdbcTemplate) {
    fun insertManual(login: String): String? =
        jdbc.query(
            """
            INSERT INTO patients (id, patient_code, created_by)
            SELECT card.id, $PATIENT_CODE_SQL, card.created_by
            FROM (
                SELECT $NEXT_PATIENT_ID_SQL AS id, employee.id AS created_by
                FROM employees employee WHERE employee.login = ?
            ) card
            RETURNING patient_code
            """.trimIndent(),
            RowMapper { row, _ -> row.getString("patient_code") },
            login,
        ).singleOrNull()

    fun insertImported(filePatientKeys: List<String>, importId: Long, owner: Long) {
        jdbc.batchUpdate(
            """
            INSERT INTO patients (id, patient_code, import_id, file_patient_key, created_by)
            SELECT card.id, $PATIENT_CODE_SQL, ?, ?, ?
            FROM (SELECT $NEXT_PATIENT_ID_SQL AS id) card
            ON CONFLICT (import_id, file_patient_key) DO NOTHING
            """.trimIndent(),
            filePatientKeys.distinct().map { key -> arrayOf<Any?>(importId, key, owner) },
        )
    }

    private companion object {
        const val NEXT_PATIENT_ID_SQL = "nextval(pg_get_serial_sequence('patients', 'id'))"
        const val PATIENT_CODE_SQL = "'P-' || card.id"
    }
}
