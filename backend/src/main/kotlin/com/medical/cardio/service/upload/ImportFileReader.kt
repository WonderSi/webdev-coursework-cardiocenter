package com.medical.cardio.service.upload

import com.medical.cardio.dto.PatientImportError
import org.apache.commons.csv.CSVFormat
import org.apache.poi.poifs.filesystem.FileMagic
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.UncheckedIOException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.Path

internal data class ImportRow(val number: Int, val cells: Map<Int, String>)

internal object ImportFileReader {
    fun read(path: Path, format: ImportFormat, encoding: ImportEncoding, consume: (ImportRow) -> Unit) {
        val signature = Files.newInputStream(path).buffered().use { FileMagic.valueOf(it) }
        when (format) {
            ImportFormat.CSV -> {
                if (signature != FileMagic.UNKNOWN) {
                    invalidFile("Содержимое файла не соответствует формату CSV.")
                }
                readCsv(path, encoding, consume)
            }
            ImportFormat.XLS -> {
                if (signature != FileMagic.OLE2) invalidFile("Содержимое файла не соответствует формату XLS.")
                ImportExcelReader.readXls(path, consume)
            }
            ImportFormat.XLSX -> {
                if (signature != FileMagic.OOXML) invalidFile("Содержимое файла не соответствует формату XLSX.")
                ImportExcelReader.readXlsx(path, consume)
            }
        }
    }

    private fun readCsv(path: Path, encoding: ImportEncoding, consume: (ImportRow) -> Unit) {
        val decoder = encoding.charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        Files.newInputStream(path).buffered().use { input ->
            input.mark(3)
            val bom = input.readNBytes(3).contentEquals(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()))
            if (bom && encoding != ImportEncoding.UTF8) invalidFile("BOM UTF-8 не соответствует выбранной кодировке.")
            if (!bom) input.reset()
            InputStreamReader(input, decoder).buffered().use { reader ->
                var lineNumber = 0
                while (true) {
                    lineNumber++
                    val line = readCsvLine(reader, lineNumber) ?: break
                    checkRowNumber(lineNumber)
                    if (line.isBlank()) continue
                    val record = try {
                        CSVFormat.RFC4180.parse(line.reader()).use { it.iterator().next().toList() }
                    } catch (exception: UncheckedIOException) {
                        rowError(lineNumber, "_row", "Некорректная строка CSV. Проверьте разделители и кавычки.")
                    }
                    val cells = mutableMapOf<Int, String>()
                    record.forEachIndexed { column, value -> putCell(cells, column, value, lineNumber) }
                    consume(ImportRow(lineNumber, cells))
                }
            }
        }
    }

    private fun readCsvLine(reader: BufferedReader, number: Int): String? {
        val line = StringBuilder()
        while (true) {
            when (val char = reader.read()) {
                -1 -> return line.takeIf { it.isNotEmpty() }?.toString()
                10 -> return line.toString()
                13 -> {
                    reader.mark(1)
                    if (reader.read() != 10) reader.reset()
                    return line.toString()
                }
                else -> {
                    if (line.length >= ImportLimits.COLUMNS * (ImportLimits.CELL_CHARS * 2 + 3)) {
                        rowError(number, "_row", "Строка превышает допустимую длину.")
                    }
                    line.append(char.toChar())
                }
            }
        }
    }
}

internal fun checkRowNumber(number: Int) {
    if (number !in 1..ImportLimits.ROWS + 1) {
        throw ImportFileException("IMPORT_ROW_LIMIT", "Файл содержит более ${ImportLimits.ROWS} строк данных.")
    }
}

internal fun putCell(cells: MutableMap<Int, String>, column: Int, value: String, row: Int) {
    val normalized = value.trim()
    if (column !in 0 until ImportLimits.COLUMNS || value.length > ImportLimits.CELL_CHARS) {
        rowError(row, "_row", "Превышен лимит столбцов или длины ячейки.")
    }
    if (cells.put(column, normalized) != null) rowError(row, "_row", "Столбец указан дважды.")
}

internal fun rowError(row: Int, field: String, reason: String): Nothing =
    throw ImportFileException("IMPORT_INVALID_ROWS", "Файл отклонён из-за ошибки в строке.", PatientImportError(row, field, reason))
