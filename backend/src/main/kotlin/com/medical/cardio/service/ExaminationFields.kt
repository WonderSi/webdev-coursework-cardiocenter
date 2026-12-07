package com.medical.cardio.service

import com.medical.cardio.validation.MedicalConstraints
import java.math.BigDecimal
import java.time.LocalDate

internal object ExaminationFields {
    fun parse(values: Map<String, String>): ExaminationValues {
        val start = parseDate("observed_from", values["observed_from"].orEmpty())
        val end = parseDate("observed_to", values["observed_to"].orEmpty())
        if (end < start) invalidExaminationField("observed_to", "Конец периода раньше начала.")
        return ExaminationValues(
            start, end,
            parseInteger("age_years", values["age_years"].orEmpty()),
            parseInteger("gender_code", values["gender_code"].orEmpty()),
            parseInteger("district_code", values["district_code"].orEmpty()),
            parseInteger("profession_code", values["profession_code"].orEmpty()),
            parseInteger("alcohol_code", values["alcohol_code"].orEmpty()),
            parseInteger("chronic_lung_disease", values["chronic_lung_disease"].orEmpty()) == 1,
            numericColumns.associateWith { field -> parseDecimal(field, values[field].orEmpty()) },
            unit(values, "apolipoprotein_a"),
            unit(values, "apolipoprotein_b"),
        )
    }

    private fun unit(values: Map<String, String>, analyte: String): String? {
        val unitField = "${analyte}_unit"
        val unit = values[unitField].orEmpty()
        if (values[analyte].isNullOrEmpty() != unit.isEmpty()) {
            invalidExaminationField(unitField, "Значение и единицу измерения нужно указать вместе.")
        }
        return unit.takeIf { it.isNotEmpty() }?.let { safeText(unitField, it, 30) }
    }

    fun safeText(field: String, value: String, max: Int): String {
        if (value.isEmpty() || value.length > max) invalidExaminationField(field, "Укажите текст длиной от 1 до $max символов.")
        if (value.first() in "=+-@＝＋－＠" || value.any { it.isISOControl() || it == '\uFEFF' }) {
            invalidExaminationField(field, "Недопустимый текст или формула.")
        }
        return value
    }

    fun parseDate(field: String, raw: String): LocalDate {
        if (!isoDate.matches(raw) || raw.startsWith("0000")) invalidExaminationField(field, "Укажите дату в формате YYYY-MM-DD.")
        return runCatching { LocalDate.parse(raw) }.getOrElse { invalidExaminationField(field, "Укажите существующую календарную дату.") }
    }

    fun parseInteger(field: String, raw: String, offset: Int = 0): Int {
        val range = integerRanges.getValue(field)
        val allowed = (range.first + offset)..(range.last + offset)
        val number = raw.toBigDecimalOrNull()
        if (number == null || number !in allowed.first.toBigDecimal()..allowed.last.toBigDecimal() ||
            number.stripTrailingZeros().scale() > 0) {
            invalidExaminationField(field, "Укажите целое число от ${allowed.first} до ${allowed.last}.")
        }
        return number.toInt() - offset
    }

    fun parseDecimal(field: String, raw: String): BigDecimal? {
        if (raw.isEmpty() && field !in requiredColumns) return null
        val number = raw.toBigDecimalOrNull() ?: invalidExaminationField(field, "Укажите число.")
        if (number.scale() !in -16..16 || number.precision() > 24) {
            invalidExaminationField(field, "Число превышает допустимую точность.")
        }
        val range = measurementRanges[field]
        if (range != null && number !in range) {
            invalidExaminationField(field, "Число вне диапазона ${range.start}–${range.endInclusive}.")
        }
        if (range == null && !field.startsWith("apolipoprotein_") && number.signum() < 0) {
            invalidExaminationField(field, "Укажите неотрицательное число.")
        }
        return number
    }

    private val isoDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    val numericColumns = listOf(
        "height_cm", "weight_kg", "hip_circumference_cm", "glucose_mmol_l", "cholesterol_mmol_l",
        "hdl_mmol_l", "ldl_mmol_l", "non_hdl_mmol_l", "vldl_mmol_l", "triglycerides_mmol_l",
        "apolipoprotein_a", "apolipoprotein_b",
    )
    val requiredColumns = listOf(
        "observed_from", "observed_to", "age_years", "gender_code", "district_code",
        "profession_code", "alcohol_code", "chronic_lung_disease", "height_cm", "weight_kg",
    )
    val columns = (requiredColumns + numericColumns + listOf("apolipoprotein_a_unit", "apolipoprotein_b_unit")).distinct()
    private val integerRanges = mapOf(
        "age_years" to MedicalConstraints.AGE_MIN..MedicalConstraints.AGE_MAX,
        "gender_code" to 1..2,
        "district_code" to 1..6,
        "profession_code" to 1..13,
        "alcohol_code" to 0..2,
        "chronic_lung_disease" to 0..1,
    )
    private val measurementRanges = mapOf(
        "height_cm" to MedicalConstraints.HEIGHT_MIN.toBigDecimal()..MedicalConstraints.HEIGHT_MAX.toBigDecimal(),
        "weight_kg" to MedicalConstraints.WEIGHT_MIN.toBigDecimal()..MedicalConstraints.WEIGHT_MAX.toBigDecimal(),
        "hip_circumference_cm" to MedicalConstraints.HIP_MIN.toBigDecimal()..MedicalConstraints.HIP_MAX.toBigDecimal(),
    )
}

internal class ExaminationFieldException(val field: String, message: String) : IllegalArgumentException(message)

internal fun invalidExaminationField(field: String, message: String): Nothing =
    throw ExaminationFieldException(field, message)

internal data class ExaminationValues(
    val observedFrom: LocalDate,
    val observedTo: LocalDate,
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
