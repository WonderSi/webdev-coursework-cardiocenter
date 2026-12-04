package com.medical.cardio.service.upload

import com.medical.cardio.dto.PatientImportJobResponse
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.Role
import com.medical.cardio.repository.EmployeeRepository
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import java.util.Locale
import java.util.UUID

@Service
internal class PatientImportService(
    private val employees: EmployeeRepository,
    private val jobs: ImportJobRepository,
    private val storage: ImportStorage,
) {
    fun submit(file: MultipartFile, login: String, encoding: String?, idempotencyKey: String?): PatientImportJobResponse {
        val owner = employee(login)
        if (file.isEmpty) invalidFile("Файл пуст.")
        if (file.size > ImportLimits.FILE_BYTES) throw ImportFileException("IMPORT_TOO_LARGE", "Размер файла превышает 10 МБ.")
        val name = file.originalFilename.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
        if (name.length !in 1..255 || name.any { it.isISOControl() }) invalidFile("Некорректное имя файла.")
        val format = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "csv" -> ImportFormat.CSV
            "xls" -> ImportFormat.XLS
            "xlsx" -> ImportFormat.XLSX
            else -> throw ImportFileException("IMPORT_UNSUPPORTED_FORMAT", "Допустимые форматы: CSV, XLS, XLSX.")
        }
        val selectedEncoding = when (encoding?.trim()?.lowercase(Locale.ROOT)) {
            null, "utf-8" -> ImportEncoding.UTF8
            "windows-1251" -> ImportEncoding.WINDOWS_1251
            else -> invalidFile("Допустимые кодировки CSV: UTF-8 и Windows-1251.")
        }
        if (format != ImportFormat.CSV && encoding != null) invalidFile("Кодировка указывается только для CSV.")
        if (idempotencyKey != null && !keyPattern.matches(idempotencyKey)) invalidFile("Некорректный Idempotency-Key.")

        val id = UUID.randomUUID()
        val hash = storage.store(id, file)
        try {
            val response = jobs.enqueue(ImportJob(id, owner.id, name, hash, format, selectedEncoding), idempotencyKey)
            if (response.jobId != id) runCatching { storage.delete(id) }
            return response
        } catch (exception: ImportFileException) {
            runCatching { storage.delete(id) }
            throw exception
        }
    }

    fun get(id: UUID, login: String): PatientImportJobResponse {
        val owner = employee(login)
        return jobs.get(id, owner.id, owner.role == Role.SUPER_ADMIN)
            ?: throw NoSuchElementException("Import job not found")
    }

    private fun employee(login: String): EmployeeEntity =
        employees.findByLogin(login) ?: throw NoSuchElementException("Employee not found")

    private companion object {
        val keyPattern = Regex("[A-Za-z0-9._-]{1,100}")
    }
}
