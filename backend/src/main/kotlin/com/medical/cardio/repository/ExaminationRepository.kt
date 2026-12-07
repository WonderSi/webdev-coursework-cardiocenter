package com.medical.cardio.repository

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.dto.ExaminationHistoryItem
import com.medical.cardio.service.ExaminationFields
import com.medical.cardio.service.ExaminationValues
import com.medical.cardio.service.upload.ImportObservation
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Statement
import java.time.LocalDate
import java.time.OffsetDateTime

@Repository
internal class ExaminationRepository(private val jdbc: JdbcTemplate, private val json: ObjectMapper) {
    fun findHistory(patientCode: String, size: Int, offset: Long): List<ExaminationHistoryItem>? {
        val rows = jdbc.query(
            """
            SELECT examination.*
            FROM patients patient
            LEFT JOIN LATERAL (
                SELECT id, recorded_at, revision, $columns
                FROM examinations
                WHERE patient_id = patient.id
                ORDER BY observed_from, id
                LIMIT ? OFFSET ?
            ) examination ON true
            WHERE patient.patient_code = ?
            ORDER BY examination.observed_from, examination.id
            """.trimIndent(),
            RowMapper { row, _ -> row.historyItem() },
            size, offset, patientCode,
        )
        return if (rows.isEmpty()) null else rows.filterNotNull()
    }

    fun findByCardAndId(patientCode: String, examinationId: Long): ExaminationHistoryItem? =
        jdbc.query(
            """
            SELECT e.*
            FROM examinations e JOIN patients p ON p.id = e.patient_id
            WHERE p.patient_code = ? AND e.id = ?
            """.trimIndent(),
            RowMapper { row, _ -> row.historyItem() },
            patientCode, examinationId,
        ).singleOrNull()

    fun findForUpdate(patientCode: String, examinationId: Long): LockedExamination? =
        jdbc.query(
            """
            SELECT e.*
            FROM examinations e JOIN patients p ON p.id = e.patient_id
            WHERE p.patient_code = ? AND e.id = ?
            FOR UPDATE OF e
            """.trimIndent(),
            RowMapper { row, _ -> LockedExamination(row.getLong("patient_id"), checkNotNull(row.historyItem())) },
            patientCode, examinationId,
        ).singleOrNull()

    fun updateIfChanged(examinationId: Long, changes: Map<String, Any?>): ExaminationHistoryItem? {
        require(changes.isNotEmpty() && changes.keys.all(fields::contains))
        val assignments = changes.keys.joinToString(", ") { "$it = ?" }
        val differences = changes.keys.joinToString(" OR ") { "$it IS DISTINCT FROM ?" }
        val values = changes.values.toList()
        return jdbc.query(
            """
            UPDATE examinations
            SET $assignments, revision = revision + 1
            WHERE id = ? AND ($differences)
            RETURNING *
            """.trimIndent(),
            RowMapper { row, _ -> row.historyItem() },
            *(values + examinationId + values).toTypedArray(),
        ).singleOrNull()
    }

    fun recordChange(patientId: Long, before: ExaminationHistoryItem, after: ExaminationHistoryItem, editor: String) {
        val written = jdbc.update(
            """
            INSERT INTO clinical_changes (patient_id, examination_id, changed_by, before_values, after_values)
            SELECT ?, ?, id, CAST(? AS jsonb), CAST(? AS jsonb)
            FROM employees WHERE login = ?
            """.trimIndent(),
            patientId, before.id, json.writeValueAsString(before), json.writeValueAsString(after), editor,
        )
        check(written == 1) { "Could not record the examination change" }
    }

    fun insertManual(patientCode: String, login: String, values: ExaminationValues): Boolean =
        jdbc.update(
            """
            INSERT INTO examinations (patient_id, recorded_by, $columns)
            SELECT patient.id, employee.id, $placeholders
            FROM patients patient JOIN employees employee ON employee.login = ?
            WHERE patient.patient_code = ?
            """.trimIndent(),
            *parameters(values).plus(listOf(login, patientCode)).toTypedArray(),
        ) == 1

    fun insertImported(rows: List<ImportObservation>, importId: Long, owner: Long) {
        val updates = jdbc.batchUpdate(
            """
            INSERT INTO examinations (patient_id, import_id, file_row, recorded_by, $columns)
            SELECT patient.id, patient.import_id, ?, ?, $placeholders
            FROM patients patient WHERE patient.import_id = ? AND patient.file_patient_key = ?
            """.trimIndent(),
            rows.map { row ->
                listOf(row.row, owner).plus(parameters(row.values)).plus(listOf(importId, row.key)).toTypedArray()
            },
        )
        check(updates.all { it == 1 || it == Statement.SUCCESS_NO_INFO })
    }

    private fun parameters(values: ExaminationValues): List<Any?> =
        listOf(
            values.observedFrom, values.observedTo, values.age, values.gender, values.district,
            values.profession, values.alcohol, values.chronicLungDisease,
        ) + ExaminationFields.numericColumns.map { values.measurements[it] } +
            listOf(values.apolipoproteinAUnit, values.apolipoproteinBUnit)

    private fun ResultSet.historyItem(): ExaminationHistoryItem? {
        val id = getObject("id", Long::class.javaObjectType) ?: return null
        val from = getObject("observed_from", LocalDate::class.java)
        val to = getObject("observed_to", LocalDate::class.java)
        val singleDay = from == to
        return ExaminationHistoryItem(
            id = id,
            examinationDate = from.takeIf { singleDay },
            periodStart = from.takeUnless { singleDay },
            periodEnd = to.takeUnless { singleDay },
            recordedAt = getObject("recorded_at", OffsetDateTime::class.java),
            revision = getInt("revision"),
            age = getObject("age_years", Int::class.javaObjectType),
            gender = getObject("gender_code", Int::class.javaObjectType),
            region = getObject("district_code", Int::class.javaObjectType),
            profession = getObject("profession_code", Int::class.javaObjectType),
            alcohol = getObject("alcohol_code", Int::class.javaObjectType)?.plus(1),
            chronicLungDisease = getObject("chronic_lung_disease", Boolean::class.javaObjectType)?.let { if (it) 1 else 0 },
            height = getBigDecimal("height_cm"),
            weight = getBigDecimal("weight_kg"),
            hipMeasurement = getBigDecimal("hip_circumference_cm"),
            glucose = getBigDecimal("glucose_mmol_l"),
            cholesterol = getBigDecimal("cholesterol_mmol_l"),
            hdlCholesterol = getBigDecimal("hdl_mmol_l"),
            ldlCholesterol = getBigDecimal("ldl_mmol_l"),
            nonHdlCholesterol = getBigDecimal("non_hdl_mmol_l"),
            vldlCholesterol = getBigDecimal("vldl_mmol_l"),
            triglycerides = getBigDecimal("triglycerides_mmol_l"),
            apolipoproteinA = getBigDecimal("apolipoprotein_a"),
            apolipoproteinAUnit = getString("apolipoprotein_a_unit"),
            apolipoproteinB = getBigDecimal("apolipoprotein_b"),
            apolipoproteinBUnit = getString("apolipoprotein_b_unit"),
        )
    }

    private companion object {
        val fields = listOf(
            "observed_from", "observed_to", "age_years", "gender_code", "district_code", "profession_code",
            "alcohol_code", "chronic_lung_disease",
        ) + ExaminationFields.numericColumns + listOf("apolipoprotein_a_unit", "apolipoprotein_b_unit")
        val columns = fields.joinToString(", ")
        val placeholders = fields.joinToString(", ") { "?" }
    }
}

internal data class LockedExamination(val patientId: Long, val item: ExaminationHistoryItem)
