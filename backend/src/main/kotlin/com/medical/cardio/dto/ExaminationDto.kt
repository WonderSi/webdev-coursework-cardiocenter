package com.medical.cardio.dto

import com.fasterxml.jackson.databind.JsonNode
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

data class PatientCardResponse(
    @field:Schema(description = "Постоянный код карточки пациента", example = "P-17")
    val patientCode: String,
)

data class PatientCardListItem(
    val patientCode: String,
    val createdAt: OffsetDateTime,
    @field:Schema(description = "ID пакета для карточки, созданной импортом")
    val importId: Long?,
)

data class PatientCardsPage(
    val items: List<PatientCardListItem>,
    @field:Schema(description = "Общее количество карточек с учётом фильтра")
    val total: Long,
    val page: Int,
    val size: Int,
)

internal data class PatientCardFilters(
    val importId: Long?,
    val patientCode: String?,
    val imported: Boolean?,
    val observedFrom: LocalDate?,
    val observedTo: LocalDate?,
    val districtCode: Int?,
)

data class ManualExaminationRequest(
    @field:Schema(hidden = true)
    val patientCode: String? = null,
    @field:Schema(description = "Дата обследования за один день. Передаётся отдельно от границ периода.", format = "date")
    val examinationDate: String? = null,
    @field:Schema(description = "Первый день периода наблюдения", format = "date")
    val periodStart: String? = null,
    @field:Schema(description = "Последний день периода наблюдения", format = "date")
    val periodEnd: String? = null,
    @field:Schema(description = "Хронические заболевания лёгких, 0 или 1", type = "integer", requiredMode = Schema.RequiredMode.REQUIRED)
    val chronicLungDisease: BigDecimal? = null,
    @field:Schema(description = "Код пола 1–2", type = "integer", requiredMode = Schema.RequiredMode.REQUIRED)
    val gender: BigDecimal? = null,
    @field:Schema(description = "Возраст в полных годах", type = "integer", requiredMode = Schema.RequiredMode.REQUIRED)
    val age: BigDecimal? = null,
    @field:Schema(description = "Рост, см", requiredMode = Schema.RequiredMode.REQUIRED)
    val height: BigDecimal? = null,
    @field:Schema(description = "Вес, кг", requiredMode = Schema.RequiredMode.REQUIRED)
    val weight: BigDecimal? = null,
    @field:Schema(description = "Обхват бёдер, см")
    val hipMeasurement: BigDecimal? = null,
    @field:Schema(description = "Алкоголь. 1 — никогда, 2 — ранее, 3 — сейчас", type = "integer", requiredMode = Schema.RequiredMode.REQUIRED)
    val alcohol: BigDecimal? = null,
    @field:Schema(description = "Код профессии 1–13", type = "integer", requiredMode = Schema.RequiredMode.REQUIRED)
    val profession: BigDecimal? = null,
    @field:Schema(description = "Код района 1–6", type = "integer", requiredMode = Schema.RequiredMode.REQUIRED)
    val region: BigDecimal? = null,
    @field:Schema(description = "Глюкоза, ммоль/л")
    val glucose: BigDecimal? = null,
    @field:Schema(description = "Общий холестерин, ммоль/л")
    val cholesterol: BigDecimal? = null,
    @field:Schema(description = "Холестерин ЛПВП, ммоль/л")
    val hdlCholesterol: BigDecimal? = null,
    @field:Schema(description = "Холестерин ЛПНП, ммоль/л")
    val ldlCholesterol: BigDecimal? = null,
    @field:Schema(description = "Триглицериды, ммоль/л")
    val triglycerides: BigDecimal? = null,
)

data class ExaminationEditRequest(
    @field:Schema(description = "Версия обследования из истории", type = "integer", format = "int32", minimum = "1", example = "1",
        requiredMode = Schema.RequiredMode.REQUIRED)
    val revision: JsonNode? = null,
    @field:Schema(description = "Изменяемые поля обследования. Для очистки необязательного поля передаётся null.",
        example = """{"weight": 78.5}""", requiredMode = Schema.RequiredMode.REQUIRED)
    val changes: Map<String, JsonNode?> = emptyMap(),
)

data class ExaminationHistoryItem(
    val id: Long,
    val examinationDate: LocalDate?,
    val periodStart: LocalDate?,
    val periodEnd: LocalDate?,
    val recordedAt: OffsetDateTime,
    val revision: Int,
    val age: Int?,
    val gender: Int?,
    val region: Int?,
    val profession: Int?,
    @field:Schema(description = "Алкоголь. 1 — никогда, 2 — ранее, 3 — сейчас")
    val alcohol: Int?,
    @field:Schema(description = "Хронические заболевания лёгких, 0 или 1. Null означает отсутствие данных.")
    val chronicLungDisease: Int?,
    val height: BigDecimal?,
    val weight: BigDecimal?,
    val hipMeasurement: BigDecimal?,
    val glucose: BigDecimal?,
    val cholesterol: BigDecimal?,
    val hdlCholesterol: BigDecimal?,
    val ldlCholesterol: BigDecimal?,
    val nonHdlCholesterol: BigDecimal?,
    val vldlCholesterol: BigDecimal?,
    val triglycerides: BigDecimal?,
    val apolipoproteinA: BigDecimal?,
    val apolipoproteinAUnit: String?,
    val apolipoproteinB: BigDecimal?,
    val apolipoproteinBUnit: String?,
)
