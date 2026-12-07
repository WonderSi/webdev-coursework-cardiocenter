package com.medical.cardio.repository

import com.medical.cardio.dto.PatientCardFilters
import com.medical.cardio.dto.PatientCardListItem
import com.medical.cardio.dto.PatientCardsPage
import org.springframework.data.domain.Sort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime

@Repository
internal class PatientCardRepository(private val jdbc: JdbcTemplate) {
    fun findByCode(patientCode: String): PatientCardListItem? =
        jdbc.query(
            "SELECT patient_code, created_at, import_id FROM patients WHERE patient_code = ? AND archived_at IS NULL",
            cardMapper, patientCode,
        ).singleOrNull()

    fun lockActiveId(patientCode: String): Long? = jdbc.query(
        "SELECT id FROM patients WHERE patient_code = ? AND archived_at IS NULL FOR SHARE",
        RowMapper { row, _ -> row.getLong("id") }, patientCode,
    ).singleOrNull()

    fun findPage(
        page: Int,
        size: Int,
        direction: Sort.Direction,
        filters: PatientCardFilters,
    ): PatientCardsPage {
        val examinationConditions = listOfNotNull(
            "e.observed_to >= ?".takeIf { filters.observedFrom != null },
            "e.observed_from <= ?".takeIf { filters.observedTo != null },
            "e.district_code = ?".takeIf { filters.districtCode != null },
        )
        val matchingExamination = examinationConditions.takeIf { it.isNotEmpty() }?.let {
            "EXISTS (SELECT 1 FROM examinations e WHERE e.patient_id = p.id AND e.archived_at IS NULL AND ${it.joinToString(" AND ")})"
        }
        val conditions = listOfNotNull(
            "p.archived_at IS NULL",
            "p.import_id = ?".takeIf { filters.importId != null },
            "p.patient_code = ?".takeIf { filters.patientCode != null },
            "p.import_id IS NULL".takeIf { filters.imported == false },
            "p.import_id IS NOT NULL".takeIf { filters.imported == true },
            matchingExamination,
        )
        val filter = conditions.joinToString(" AND ", prefix = "WHERE ")
        val parameters = listOfNotNull<Any>(
            filters.importId, filters.patientCode, filters.observedFrom, filters.observedTo, filters.districtCode,
        ).toTypedArray()
        val total = checkNotNull(jdbc.queryForObject(
            "SELECT count(*) FROM patients p $filter",
            Long::class.javaObjectType,
            *parameters,
        ))
        val items = jdbc.query(
            """
            SELECT patient_code, created_at, import_id
            FROM patients p
            $filter
            ORDER BY p.id ${direction.name}
            LIMIT ? OFFSET ?
            """.trimIndent(),
            cardMapper,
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
        val cardMapper = RowMapper { row, _ ->
            PatientCardListItem(
                patientCode = row.getString("patient_code"),
                createdAt = row.getObject("created_at", OffsetDateTime::class.java),
                importId = row.getObject("import_id", Long::class.javaObjectType),
            )
        }
        const val NEXT_PATIENT_ID_SQL = "nextval(pg_get_serial_sequence('patients', 'id'))"
        const val PATIENT_CODE_SQL = "'P-' || card.id"
    }
}
