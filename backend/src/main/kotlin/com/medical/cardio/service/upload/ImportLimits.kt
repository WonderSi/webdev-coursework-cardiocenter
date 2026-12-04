package com.medical.cardio.service.upload

import com.medical.cardio.dto.PatientImportError
import java.nio.charset.Charset

internal object ImportLimits {
    const val FILE_BYTES = 10L * 1024 * 1024
    const val XLSX_EXPANDED_BYTES = 48L * 1024 * 1024
    const val SHARED_STRINGS_BYTES = 2L * 1024 * 1024
    const val XLSX_ENTRIES = 100
    const val ROWS = 10_000
    const val COLUMNS = 30
    const val CELL_CHARS = 256
    const val ERRORS = 100
    const val QUEUE_SIZE = 20
    const val ATTEMPTS = 3
    const val BATCH_SIZE = 250
}

internal enum class ImportFormat { CSV, XLS, XLSX }

internal enum class ImportEncoding(val charset: Charset) {
    UTF8(Charsets.UTF_8),
    WINDOWS_1251(Charset.forName("windows-1251")),
}

internal class ImportFileException(
    val code: String,
    message: String,
    val error: PatientImportError? = null,
) : RuntimeException(message)

internal fun invalidFile(message: String): Nothing =
    throw ImportFileException("IMPORT_INVALID_FILE", message)
