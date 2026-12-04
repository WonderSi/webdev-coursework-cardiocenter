package com.medical.cardio.service.upload

import com.medical.cardio.service.ExaminationFieldException
import com.medical.cardio.service.ExaminationFields
import com.medical.cardio.service.ExaminationValues
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.util.Locale

@Component
internal class ImportTemplate {
    fun generate(): ByteArray = XSSFWorkbook().use { book ->
        val sheet = book.createSheet("Данные")
        val header = sheet.createRow(0)
        columns.forEachIndexed { index, name ->
            header.createCell(index).setCellValue(name)
            sheet.setColumnWidth(index, 6200)
        }
        sheet.createFreezePane(0, 1)
        val textStyle = book.createCellStyle().apply { dataFormat = book.createDataFormat().getFormat("@") }
        repeat(3) { sheet.setDefaultColumnStyle(it, textStyle) }
        val reference = book.createSheet("Справочник")
        listOf(
            "Шаблон" to "Версия $VERSION. Первая строка содержит имена столбцов.",
            "file_patient_key" to "Текстовый ключ пациента внутри файла. Используйте тот же ключ для его обследований.",
            "observed_from, observed_to" to "Даты в формате YYYY-MM-DD. Для обследования за один день укажите одну дату в обоих полях.",
            "Обязательные столбцы" to requiredColumns.joinToString(", "),
            "gender_code" to "1 — мужской, 2 — женский",
            "district_code" to "Коды районов 1–5, 6 — сельская местность",
            "profession_code" to "Коды 1–13 по notebook-13-v1",
            "alcohol_code" to "0 — нет, 1 — ранее, 2 — сейчас",
            "chronic_lung_disease" to "0 — нет, 1 — есть",
            "Числа" to "Дробные числа с десятичной точкой. Пустая ячейка допустима в необязательном столбце.",
            "Аполипопротеины" to "Для каждого значения укажите единицу измерения.",
            "CSV" to "Разделитель — запятая. Кодировка UTF-8 по умолчанию. Windows-1251 выбирается при загрузке.",
        ).forEachIndexed { index, (field, description) ->
            reference.createRow(index).apply {
                createCell(0).setCellValue(field)
                createCell(1).setCellValue(description)
            }
        }
        reference.setColumnWidth(0, 7300)
        reference.setColumnWidth(1, 26000)
        ByteArrayOutputStream().use { output ->
            book.write(output)
            output.toByteArray()
        }
    }

    fun header(row: ImportRow): Map<Int, String> {
        if (row.number != 1) invalidFile("Заголовки должны находиться в первой строке.")
        val names = row.cells.mapValues { (_, value) -> value.lowercase(Locale.ROOT) }
        if (names.values.any { it !in columns } || names.values.toSet().size != names.size) {
            invalidFile("Первая строка содержит неизвестные, пустые или повторяющиеся заголовки.")
        }
        val missing = requiredColumns.filter { it !in names.values }
        if (missing.isNotEmpty()) invalidFile("Пропущены обязательные столбцы: ${missing.joinToString(", ")}.")
        return names
    }

    fun observation(row: ImportRow, header: Map<Int, String>): ImportObservation {
        if (row.cells.keys.any { it !in header }) rowError(row.number, "_row", "Есть ячейка без заголовка.")
        val values = header.entries.associate { (index, field) -> field to row.cells[index].orEmpty() }
        try {
            val key = ExaminationFields.safeText("file_patient_key", values.getValue("file_patient_key"), 100)
            return ImportObservation(row.number, key, ExaminationFields.parse(values))
        } catch (exception: ExaminationFieldException) {
            rowError(row.number, exception.field, exception.message.orEmpty())
        }
    }

    companion object {
        const val VERSION = 1
        private val requiredColumns = listOf("file_patient_key") + ExaminationFields.requiredColumns
        private val columns = listOf("file_patient_key") + ExaminationFields.columns
    }
}

internal data class ImportObservation(
    val row: Int,
    val key: String,
    val values: ExaminationValues,
)
