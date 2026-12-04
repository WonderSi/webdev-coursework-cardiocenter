package com.medical.cardio.service.upload

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.dto.PatientImportReport
import com.medical.cardio.repository.ExaminationRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.file.Files
import java.nio.file.Path

@Service
internal class PatientImportWriter(
    private val jdbc: JdbcTemplate,
    private val examinations: ExaminationRepository,
    private val jobs: ImportJobRepository,
    private val json: ObjectMapper,
) {
    @Transactional(timeout = 120)
    fun write(job: ImportJob, normalized: Path, rowCount: Int): Boolean {
        if (!jobs.lockClaim(job)) return false

        val importId = jdbc.query(
            """
            INSERT INTO patient_imports (imported_by, file_name, template_version, file_sha256)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (file_sha256) DO NOTHING
            RETURNING id
            """.trimIndent(),
            RowMapper { row, _ -> row.getLong("id") }, job.owner, job.name, ImportTemplate.VERSION, job.hash,
        ).singleOrNull() ?: throw ImportFileException("IMPORT_DUPLICATE", "Этот файл уже импортирован.")

        var saved = 0
        Files.newBufferedReader(normalized).useLines { lines ->
            lines.map { json.readValue(it, ImportObservation::class.java) }
                .chunked(ImportLimits.BATCH_SIZE)
                .forEach { batch ->
                    insertPatients(batch, importId, job.owner)
                    examinations.insertImported(batch, importId, job.owner)
                    saved += batch.size
                }
        }
        check(saved == rowCount)
        check(jobs.finish(job, PatientImportReport("IMPORT_COMPLETED", "Файл импортирован.", saved, saved), importId))
        return true
    }

    private fun insertPatients(rows: List<ImportObservation>, importId: Long, owner: Long) {
        jdbc.batchUpdate(
            """
            INSERT INTO patients (id, patient_code, import_id, file_patient_key, created_by)
            SELECT patient_id, 'P-' || patient_id, ?, ?, ?
            FROM (SELECT nextval(pg_get_serial_sequence('patients', 'id')) AS patient_id) identity
            ON CONFLICT (import_id, file_patient_key) DO NOTHING
            """.trimIndent(),
            rows.map { it.key }.distinct().map { key -> arrayOf<Any?>(importId, key, owner) },
        )
    }
}
