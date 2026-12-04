package com.medical.cardio.service.upload

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.dto.PatientImportError
import com.medical.cardio.dto.PatientImportReport
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.openxml4j.exceptions.OpenXML4JException
import org.apache.poi.openxml4j.exceptions.OpenXML4JRuntimeException
import org.apache.poi.util.RecordFormatException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.cache.CacheManager
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.xml.sax.SAXException
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!test")
internal class PatientImportScheduling

@Component
internal class PatientImportWorker(
    private val jobs: ImportJobRepository,
    private val storage: ImportStorage,
    private val template: ImportTemplate,
    private val writer: PatientImportWriter,
    private val json: ObjectMapper,
    private val caches: ObjectProvider<CacheManager>,
) {
    @Scheduled(fixedDelay = 1000)
    fun processNext() {
        val job = jobs.claim() ?: return
        var normalized: Path? = null
        var totalRows = 0
        var terminal = false
        try {
            normalized = storage.createNormalizedFile(job.id)
            val report = prepare(job, normalized)
            totalRows = report.totalRows
            if (report.code == "IMPORT_READY") {
                terminal = writer.write(job, normalized, totalRows)
                if (terminal) runCatching { caches.ifAvailable?.getCache("dashboard-stats")?.clear() }
                    .onFailure { log.warn("Could not clear dashboard cache after import {}", job.id) }
            } else {
                terminal = jobs.finish(job, report)
            }
        } catch (exception: ImportFileException) {
            terminal = jobs.finish(
                job, PatientImportReport(exception.code, exception.message.orEmpty(), totalRows, errors = listOfNotNull(exception.error)),
            )
        } catch (exception: Exception) {
            log.warn("Patient import {} attempt {} failed with {}", job.id, job.attempts, exception.javaClass.simpleName)
            if (job.attempts >= ImportLimits.ATTEMPTS) {
                terminal = jobs.finish(job, storageFailure)
            } else {
                jobs.retry(job)
            }
        } finally {
            normalized?.let { runCatching { Files.deleteIfExists(it) } }
            if (terminal) runCatching { storage.delete(job.id) }
        }
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 60_000)
    fun cleanup() {
        jobs.expireExhausted(storageFailure)
        storage.cleanup(jobs::isActive)
    }

    private fun prepare(job: ImportJob, output: Path): PatientImportReport {
        val source = storage.source(job.id)
        check(Files.isRegularFile(source)) { "Import file is missing" }
        val errors = mutableListOf<PatientImportError>()
        var errorCount = 0
        var totalRows = 0
        var header: Map<Int, String>? = null
        val deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos()
        try {
            Files.newBufferedWriter(output).use { buffer ->
                ImportFileReader.read(source, job.format, job.encoding) { row ->
                    if (System.nanoTime() > deadline) {
                        throw ImportFileException("IMPORT_TIME_LIMIT", "Превышено время проверки файла.")
                    }
                    if (header == null) {
                        header = template.header(row)
                    } else if (row.cells.values.any { it.isNotEmpty() } || row.cells.keys.any { it !in checkNotNull(header) }) {
                        totalRows++
                        try {
                            val observation = template.observation(row, checkNotNull(header))
                            try {
                                buffer.write(json.writeValueAsString(observation))
                                buffer.newLine()
                            } catch (exception: IOException) {
                                throw UncheckedIOException(exception)
                            }
                        } catch (exception: ImportFileException) {
                            val error = exception.error ?: throw exception
                            errorCount++
                            if (errors.size < ImportLimits.ERRORS) errors.add(error)
                        }
                    }
                }
            }
        } catch (exception: CharacterCodingException) {
            invalidFile("Файл не удалось прочитать в выбранной кодировке.")
        } catch (exception: ImportFileException) {
            if (exception.error != null && errors.size < ImportLimits.ERRORS) errors.add(exception.error)
            return PatientImportReport(
                exception.code, exception.message.orEmpty(), totalRows,
                errors = errors, errorsTruncated = errorCount >= ImportLimits.ERRORS,
            )
        } catch (exception: SAXException) {
            invalidFile("Некорректная структура листа Excel.")
        } catch (exception: OpenXML4JException) {
            invalidFile("Некорректная структура книги Excel.")
        } catch (exception: OpenXML4JRuntimeException) {
            invalidFile("Некорректная структура книги Excel.")
        } catch (exception: EncryptedDocumentException) {
            invalidFile("Защищённые паролем книги не поддерживаются.")
        } catch (exception: RecordFormatException) {
            invalidFile("Книга Excel повреждена или превышает ограничения формата.")
        } catch (exception: IOException) {
            if (exception is java.nio.file.FileSystemException) throw exception
            invalidFile("Файл повреждён или превышает ограничения формата.")
        } catch (exception: IllegalArgumentException) {
            invalidFile("Содержимое файла не соответствует формату.")
        }
        if (totalRows == 0) invalidFile("Файл не содержит строк обследований.")
        if (errorCount > 0) {
            return PatientImportReport(
                "IMPORT_INVALID_ROWS", "Исправьте ошибки и загрузите файл заново.", totalRows,
                errors = errors, errorsTruncated = errorCount > errors.size,
            )
        }
        return PatientImportReport("IMPORT_READY", "Проверка завершена.", totalRows)
    }

    private companion object {
        val log = LoggerFactory.getLogger(PatientImportWorker::class.java)
        val storageFailure = PatientImportReport("IMPORT_PROCESSING_FAILED", "Не удалось обработать файл.", 0)
    }
}
