package com.medical.cardio.repository

import com.medical.cardio.dto.PatientCardListItem
import com.medical.cardio.dto.PatientCardsPage
import org.springframework.data.domain.Sort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime

@Repository
internal class PatientCardRepository(private val jdbc: JdbcTemplate) {
    fun findPage(
        page: Int,
        size: Int,
        importId: Long?,
        patientCode: String?,
        direction: Sort.Direction,
    ): PatientCardsPage {
        val conditions = listOfNotNull(
            "import_id = ?".takeIf { importId != null },
            "patient_code = ?".takeIf { patientCode != null },
        )
        val filter = if (conditions.isEmpty()) "" else conditions.joinToString(" AND ", prefix = "WHERE ")
        val parameters = listOfNotNull<Any>(importId, patientCode).toTypedArray()
        val total = checkNotNull(jdbc.queryForObject(
            "SELECT count(*) FROM patients $filter",
            Long::class.javaObjectType,
            *parameters,
        ))
        val items = jdbc.query(
            """
            SELECT patient_code, created_at, import_id
            FROM patients
            $filter
            ORDER BY id ${direction.name}
            LIMIT ? OFFSET ?
            """.trimIndent(),
            RowMapper { row, _ ->
                PatientCardListItem(
                    patientCode = row.getString("patient_code"),
                    createdAt = row.getObject("created_at", OffsetDateTime::class.java),
                    importId = row.getObject("import_id", Long::class.javaObjectType),
                )
            },
            *parameters, size, page.toLong() * size,
        )
        return PatientCardsPage(items, total, page, size)
    }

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
