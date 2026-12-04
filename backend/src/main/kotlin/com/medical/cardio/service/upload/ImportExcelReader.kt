package com.medical.cardio.service.upload

import org.apache.poi.hssf.eventusermodel.HSSFEventFactory
import org.apache.poi.hssf.eventusermodel.HSSFRequest
import org.apache.poi.hssf.record.BOFRecord
import org.apache.poi.hssf.record.BoolErrRecord
import org.apache.poi.hssf.record.EOFRecord
import org.apache.poi.hssf.record.FormulaRecord
import org.apache.poi.hssf.record.LabelRecord
import org.apache.poi.hssf.record.LabelSSTRecord
import org.apache.poi.hssf.record.MulRKRecord
import org.apache.poi.hssf.record.NumberRecord
import org.apache.poi.hssf.record.RKRecord
import org.apache.poi.hssf.record.RowRecord
import org.apache.poi.hssf.record.SSTRecord
import org.apache.poi.openxml4j.opc.OPCPackage
import org.apache.poi.openxml4j.opc.PackageAccess
import org.apache.poi.openxml4j.util.ZipSecureFile
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.util.CellReference
import org.apache.poi.util.XMLHelper
import org.apache.poi.xssf.eventusermodel.XSSFReader
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.nio.file.Path

internal object ImportExcelReader {
    fun readXlsx(path: Path, consume: (ImportRow) -> Unit) {
        verifyArchive(path)
        OPCPackage.open(path.toFile(), PackageAccess.READ).use { book ->
            val reader = XSSFReader(book).also { it.setUseReadOnlySharedStringsTable(true) }
            val strings = reader.sharedStringsTable
            val sheets = reader.sheetsData
            if (!sheets.hasNext()) invalidFile("В книге XLSX отсутствует лист данных.")
            sheets.next().use { sheet ->
                val sax = XMLHelper.newXMLReader()
                sax.contentHandler = SheetHandler({ index ->
                    strings?.getItemAt(index)?.string ?: invalidFile("Некорректная ссылка на текстовую ячейку.")
                }, consume)
                sax.parse(InputSource(sheet))
            }
        }
    }

    private fun verifyArchive(path: Path) {
        ZipSecureFile(path.toFile()).use { zip ->
            val entries = zip.entries
            val names = mutableSetOf<String>()
            val buffer = ByteArray(16 * 1024)
            var totalBytes = 0L
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!names.add(entry.name) || names.size > ImportLimits.XLSX_ENTRIES) {
                    invalidFile("В архиве XLSX слишком много частей или совпадают имена частей.")
                }
                if (entry.isDirectory) continue
                if (entry.name.contains("vbaProject", ignoreCase = true) || entry.name.startsWith("xl/externalLinks/")) {
                    invalidFile("Книги с макросами или внешними ссылками не поддерживаются.")
                }
                val limit = if (entry.name.endsWith(".xml")) ImportLimits.SHARED_STRINGS_BYTES else ImportLimits.XLSX_EXPANDED_BYTES
                // Large sheet parts are streamed; the other XML parts can be materialized by POI
                val partLimit = if (entry.name.startsWith("xl/worksheets/")) ImportLimits.XLSX_EXPANDED_BYTES else limit
                var entryBytes = 0L
                zip.getInputStream(entry).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        entryBytes += read
                        totalBytes += read
                        if (entryBytes > partLimit || totalBytes > ImportLimits.XLSX_EXPANDED_BYTES) {
                            invalidFile("Превышен лимит размера распакованного XLSX.")
                        }
                    }
                }
            }
            if ("[Content_Types].xml" !in names) invalidFile("В архиве отсутствует структура книги Excel.")
        }
    }

    fun readXls(path: Path, consume: (ImportRow) -> Unit) {
        POIFSFileSystem(path.toFile(), true).use { book ->
            if (book.root.hasEntry("_VBA_PROJECT_CUR")) invalidFile("Книги с макросами не поддерживаются.")
            var strings: SSTRecord? = null
            var started = false
            var reading = false
            var row = 0
            val cells = mutableMapOf<Int, String>()

            fun flush() {
                if (cells.isNotEmpty()) consume(ImportRow(row, cells.toMap()))
                cells.clear()
            }

            fun cell(number: Int, column: Short, value: String) {
                checkRowNumber(number)
                if (number < row) invalidFile("Строки листа XLS расположены в неверном порядке.")
                if (number != row) {
                    flush()
                    row = number
                }
                putCell(cells, column.toInt(), value, row)
            }

            val request = HSSFRequest()
            request.addListenerForAllRecords { record ->
                when (record) {
                    is SSTRecord -> strings = record
                    is BOFRecord -> {
                        if (record.type == BOFRecord.TYPE_WORKSHEET && !started) {
                            started = true
                            reading = true
                        }
                        if (record.type == BOFRecord.TYPE_EXCEL_4_MACRO || record.type == BOFRecord.TYPE_VB_MODULE) {
                            invalidFile("Книги с макросами не поддерживаются.")
                        }
                    }
                    is EOFRecord -> if (reading) {
                        flush()
                        reading = false
                    }
                }
                if (!reading) return@addListenerForAllRecords
                when (record) {
                    is RowRecord -> checkRowNumber(record.rowNumber + 1)
                    is LabelSSTRecord -> cell(record.row + 1, record.column, checkNotNull(strings).getString(record.sstIndex).string)
                    is LabelRecord -> cell(record.row + 1, record.column, record.value)
                    is NumberRecord -> cell(record.row + 1, record.column, record.value.toString())
                    is RKRecord -> cell(record.row + 1, record.column, record.rkNumber.toString())
                    is MulRKRecord -> repeat(record.numColumns) { index ->
                        cell(record.row + 1, (record.firstColumn + index).toShort(), record.getRKNumberAt(index).toString())
                    }
                    is BoolErrRecord -> {
                        if (record.isError) rowError(record.row + 1, "_row", "Ячейка Excel содержит ошибку.")
                        cell(record.row + 1, record.column, if (record.booleanValue) "1" else "0")
                    }
                    is FormulaRecord -> rowError(record.row + 1, "_row", "Формулы в ячейках не допускаются.")
                }
            }
            HSSFEventFactory().processWorkbookEvents(request, book)
            if (!started || reading) invalidFile("Книга XLS не содержит полностью читаемого листа данных.")
        }
    }

    private class SheetHandler(
        private val sharedString: (Int) -> String,
        private val consume: (ImportRow) -> Unit,
    ) : DefaultHandler() {
        private var row = 0
        private var column = -1
        private var type: String? = null
        private var capture = false
        private val text = StringBuilder()
        private val cells = mutableMapOf<Int, String>()

        override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
            when (localName) {
                "row" -> {
                    val next = attrs.getValue("r")?.toIntOrNull() ?: (row + 1)
                    if (next <= row) invalidFile("Строки листа XLSX расположены в неверном порядке.")
                    checkRowNumber(next)
                    row = next
                    column = -1
                    cells.clear()
                }
                "c" -> {
                    column = attrs.getValue("r")?.let { CellReference(it).col.toInt() } ?: (column + 1)
                    type = attrs.getValue("t")
                    text.clear()
                }
                "f" -> rowError(row, "_row", "Формулы в ячейках не допускаются.")
                "v", "t" -> capture = true
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (capture) {
                if (text.length + length > ImportLimits.CELL_CHARS) rowError(row, "_row", "Ячейка превышает допустимую длину.")
                text.appendRange(ch, start, start + length)
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            when (localName) {
                "v", "t" -> capture = false
                "c" -> {
                    if (type == "e") rowError(row, "_row", "Ячейка Excel содержит ошибку.")
                    if (text.isNotEmpty()) {
                        val value = if (type == "s") sharedString(text.toString().toInt()) else text.toString()
                        putCell(cells, column, value, row)
                    }
                }
                "row" -> if (cells.isNotEmpty()) consume(ImportRow(row, cells.toMap()))
            }
        }
    }
}
