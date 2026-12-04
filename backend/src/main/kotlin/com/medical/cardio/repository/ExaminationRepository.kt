package com.medical.cardio.repository

import com.medical.cardio.service.ExaminationFields
import com.medical.cardio.service.ExaminationValues
import com.medical.cardio.service.upload.ImportObservation
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Statement

@Repository
internal class ExaminationRepository(private val jdbc: JdbcTemplate) {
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

    private companion object {
        val fields = listOf(
            "observed_from", "observed_to", "age_years", "gender_code", "district_code", "profession_code",
            "alcohol_code", "chronic_lung_disease",
        ) + ExaminationFields.numericColumns + listOf("apolipoprotein_a_unit", "apolipoprotein_b_unit")
        val columns = fields.joinToString(", ")
        val placeholders = fields.joinToString(", ") { "?" }
    }
}
