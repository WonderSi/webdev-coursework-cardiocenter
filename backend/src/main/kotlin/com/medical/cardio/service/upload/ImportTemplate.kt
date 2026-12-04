package com.medical.cardio.service.upload

import com.medical.cardio.validation.MedicalConstraints
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDate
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
        val key = safeText(row, "file_patient_key", values.getValue("file_patient_key"), 100)
        val start = parseDate(row, "observed_from", values.getValue("observed_from"))
        val end = parseDate(row, "observed_to", values.getValue("observed_to"))
        if (end < start) rowError(row.number, "observed_to", "Конец периода раньше начала.")
        return ImportObservation(
            row.number, key, start.toString(), end.toString(),
            integer(row, values, "age_years", MedicalConstraints.AGE_MIN..MedicalConstraints.AGE_MAX),
            integer(row, values, "gender_code", 1..2),
            integer(row, values, "district_code", 1..6),
            integer(row, values, "profession_code", 1..13),
            integer(row, values, "alcohol_code", 0..2),
            integer(row, values, "chronic_lung_disease", 0..1) == 1,
            numericColumns.associateWith { field -> decimal(row, values, field) },
            unit(row, values, "apolipoprotein_a"),
            unit(row, values, "apolipoprotein_b"),
        )
    }

    private fun unit(row: ImportRow, values: Map<String, String>, analyte: String): String? {
        val unitField = "${analyte}_unit"
        val unit = values[unitField].orEmpty()
        if (values[analyte].isNullOrEmpty() != unit.isEmpty()) {
            rowError(row.number, unitField, "Значение и единицу измерения нужно указать вместе.")
        }
        return unit.takeIf { it.isNotEmpty() }?.let { safeText(row, unitField, it, 30) }
    }

    private fun safeText(row: ImportRow, field: String, value: String, max: Int): String {
        if (value.isEmpty() || value.length > max) rowError(row.number, field, "Укажите текст длиной от 1 до $max символов.")
        if (value.first() in "=+-@＝＋－＠" || value.any { it.isISOControl() || it == '\uFEFF' }) {
            rowError(row.number, field, "Недопустимый текст или формула.")
        }
        return value
    }

    private fun parseDate(row: ImportRow, field: String, raw: String): LocalDate {
        if (!isoDate.matches(raw) || raw.startsWith("0000")) rowError(row.number, field, "Укажите дату в формате YYYY-MM-DD.")
        return runCatching { LocalDate.parse(raw) }.getOrElse { rowError(row.number, field, "Укажите существующую календарную дату.") }
    }

    private fun integer(row: ImportRow, values: Map<String, String>, field: String, allowed: IntRange): Int {
        val number = values.getValue(field).toBigDecimalOrNull()
        if (number == null || number !in allowed.first.toBigDecimal()..allowed.last.toBigDecimal() ||
            number.stripTrailingZeros().scale() > 0) {
            rowError(row.number, field, "Укажите целое число от ${allowed.first} до ${allowed.last}.")
        }
        return number.toInt()
    }

    private fun decimal(row: ImportRow, values: Map<String, String>, field: String): BigDecimal? {
        val raw = values[field].orEmpty()
        if (raw.isEmpty() && field !in requiredColumns) return null
        val number = raw.toBigDecimalOrNull() ?: rowError(row.number, field, "Укажите число.")
        if (number.scale() !in -16..16 || number.precision() > 24) {
            rowError(row.number, field, "Число превышает допустимую точность.")
        }
        val range = measurementRanges[field]
        if (range != null && number !in range) {
            rowError(row.number, field, "Число вне диапазона ${range.start}–${range.endInclusive}.")
        }
        if (range == null && !field.startsWith("apolipoprotein_") && number.signum() < 0) {
            rowError(row.number, field, "Укажите неотрицательное число.")
        }
        return number
    }

    companion object {
        const val VERSION = 1
        private val isoDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        val numericColumns = listOf(
            "height_cm", "weight_kg", "hip_circumference_cm", "glucose_mmol_l", "cholesterol_mmol_l",
            "hdl_mmol_l", "ldl_mmol_l", "non_hdl_mmol_l", "vldl_mmol_l", "triglycerides_mmol_l",
            "apolipoprotein_a", "apolipoprotein_b",
        )
        val requiredColumns = listOf(
            "file_patient_key", "observed_from", "observed_to", "age_years", "gender_code", "district_code",
            "profession_code", "alcohol_code", "chronic_lung_disease", "height_cm", "weight_kg",
        )
        private val columns = (requiredColumns + numericColumns + listOf("apolipoprotein_a_unit", "apolipoprotein_b_unit")).distinct()
        private val measurementRanges = mapOf(
            "height_cm" to MedicalConstraints.HEIGHT_MIN.toBigDecimal()..MedicalConstraints.HEIGHT_MAX.toBigDecimal(),
            "weight_kg" to MedicalConstraints.WEIGHT_MIN.toBigDecimal()..MedicalConstraints.WEIGHT_MAX.toBigDecimal(),
            "hip_circumference_cm" to MedicalConstraints.HIP_MIN.toBigDecimal()..MedicalConstraints.HIP_MAX.toBigDecimal(),
        )
    }
}

internal data class ImportObservation(
    val row: Int,
    val key: String,
    val observedFrom: String,
    val observedTo: String,
    val age: Int,
    val gender: Int,
    val district: Int,
    val profession: Int,
    val alcohol: Int,
    val chronicLungDisease: Boolean,
    val measurements: Map<String, BigDecimal?>,
    val apolipoproteinAUnit: String?,
    val apolipoproteinBUnit: String?,
)
