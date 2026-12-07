package com.medical.cardio.service

import com.fasterxml.jackson.databind.JsonNode
import com.medical.cardio.dto.ExaminationHistoryItem

internal object ExaminationEdit {
    fun revision(value: JsonNode?): Int {
        if (value == null || !value.isIntegralNumber || !value.canConvertToInt() || value.intValue() <= 0) {
            invalidExaminationField("revision", "Укажите положительный целый номер версии обследования.")
        }
        return value.intValue()
    }

    fun parse(changes: Map<String, JsonNode?>): Map<String, Any?> {
        if (changes.isEmpty()) invalidExaminationField("changes", "Укажите хотя бы одно изменяемое поле.")
        val values = changes.filterKeys { it !in dateFields }.entries.associate { (field, value) ->
            val column = editableColumns[field]
                ?: invalidExaminationField("changes.$field", "Это поле нельзя редактировать.")
            column to parseValue(field, column, value?.takeUnless { it.isNull })
        }
        return values + parseDates(changes)
    }

    fun validateUnits(changes: Map<String, Any?>, current: ExaminationHistoryItem) {
        validateUnit(changes, "apolipoprotein_a", "apolipoproteinAUnit", current.apolipoproteinA, current.apolipoproteinAUnit)
        validateUnit(changes, "apolipoprotein_b", "apolipoproteinBUnit", current.apolipoproteinB, current.apolipoproteinBUnit)
    }

    private fun validateUnit(changes: Map<String, Any?>, column: String, field: String, currentValue: Any?, currentUnit: String?) {
        val unitColumn = "${column}_unit"
        val value = if (changes.containsKey(column)) changes[column] else currentValue
        val unit = if (changes.containsKey(unitColumn)) changes[unitColumn] else currentUnit
        if ((value == null) != (unit == null)) {
            invalidExaminationField("changes.$field", "Значение и единицу измерения нужно указать или очистить вместе.")
        }
    }

    private fun parseDates(changes: Map<String, JsonNode?>): Map<String, Any?> {
        if (dateFields.none(changes::containsKey)) return emptyMap()
        if (changes.containsKey("examinationDate")) {
            if (changes.containsKey("periodStart") || changes.containsKey("periodEnd")) {
                invalidExaminationField("changes.examinationDate", "Укажите одну дату обследования или обе границы периода.")
            }
            val day = parseDate(changes, "examinationDate")
            return mapOf("observed_from" to day, "observed_to" to day)
        }
        val start = parseDate(changes, "periodStart")
        val end = parseDate(changes, "periodEnd")
        if (end < start) invalidExaminationField("changes.periodEnd", "Конец периода раньше начала.")
        return mapOf("observed_from" to start, "observed_to" to end)
    }

    private fun parseDate(changes: Map<String, JsonNode?>, field: String) =
        ExaminationFields.parseDate("changes.$field", changes[field]?.textValue().orEmpty())

    private fun parseValue(field: String, column: String, value: JsonNode?): Any? {
        val errorField = "changes.$field"
        if (value == null) {
            if (column in ExaminationFields.requiredColumns) invalidExaminationField(errorField, "Укажите значение.")
            return null
        }
        if (column.endsWith("_unit")) {
            return ExaminationFields.safeText(errorField, value.textValue()?.trim().orEmpty(), 30)
        }
        if (!value.isNumber) invalidExaminationField(errorField, "Укажите число.")
        val raw = value.asText()
        return try {
            when (column) {
                in ExaminationFields.numericColumns -> ExaminationFields.parseDecimal(column, raw)
                "alcohol_code" -> ExaminationFields.parseInteger(column, raw, offset = 1)
                "chronic_lung_disease" -> ExaminationFields.parseInteger(column, raw) == 1
                else -> ExaminationFields.parseInteger(column, raw)
            }
        } catch (exception: ExaminationFieldException) {
            invalidExaminationField(errorField, exception.message.orEmpty())
        }
    }

    private val dateFields = setOf("examinationDate", "periodStart", "periodEnd")
    private val editableColumns = mapOf(
        "age" to "age_years",
        "gender" to "gender_code",
        "region" to "district_code",
        "profession" to "profession_code",
        "alcohol" to "alcohol_code",
        "chronicLungDisease" to "chronic_lung_disease",
        "height" to "height_cm",
        "weight" to "weight_kg",
        "hipMeasurement" to "hip_circumference_cm",
        "glucose" to "glucose_mmol_l",
        "cholesterol" to "cholesterol_mmol_l",
        "hdlCholesterol" to "hdl_mmol_l",
        "ldlCholesterol" to "ldl_mmol_l",
        "nonHdlCholesterol" to "non_hdl_mmol_l",
        "vldlCholesterol" to "vldl_mmol_l",
        "triglycerides" to "triglycerides_mmol_l",
        "apolipoproteinA" to "apolipoprotein_a",
        "apolipoproteinAUnit" to "apolipoprotein_a_unit",
        "apolipoproteinB" to "apolipoprotein_b",
        "apolipoproteinBUnit" to "apolipoprotein_b_unit",
    )
}

internal class ExaminationRevisionConflictException : RuntimeException()
