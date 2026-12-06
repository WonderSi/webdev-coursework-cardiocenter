package com.medical.cardio.controller

import com.medical.cardio.dto.ExaminationHistoryItem
import com.medical.cardio.dto.ManualExaminationRequest
import com.medical.cardio.dto.PatientCardFilters
import com.medical.cardio.dto.PatientCardResponse
import com.medical.cardio.dto.PatientCardsPage
import com.medical.cardio.service.ExaminationFields
import com.medical.cardio.service.PatientService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "Клинические данные", description = "Работа с клиническим датасетом. Доступ DOCTOR и SUPER_ADMIN.")
@SecurityRequirement(name = "cookieAuth")
@RestController
@RequestMapping("/api/admin/patients")
internal class PatientController(
    private val patients: PatientService,
) {
    @Operation(
        summary = "Получить список карточек пациентов",
        description = "Порядок задаётся параметром sort, по умолчанию desc. " +
            "Условия по периоду наблюдения и району проверяются в одном обследовании карточки."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Страница карточек и общее количество", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    ])
    @GetMapping
    fun listCards(
        @Parameter(description = "Номер страницы от нуля") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "Размер страницы от 1 до 100") @RequestParam(defaultValue = "50") size: Int,
        @Parameter(description = "ID успешного импорта из отчёта задачи") @RequestParam(required = false) importId: Long?,
        @Parameter(description = "Точный код карточки, например P-17") @RequestParam(required = false) patientCode: String?,
        @Parameter(description = "Порядок по ID. По умолчанию desc.", schema = Schema(allowableValues = ["asc", "desc"]))
        @RequestParam(defaultValue = "desc") sort: String,
        @Parameter(description = "Источник карточки. true — импорт, false — ручное создание")
        @RequestParam(required = false) imported: Boolean?,
        @Parameter(description = "Начало периода поиска, включительно", schema = Schema(format = "date"))
        @RequestParam(required = false) observedFrom: String?,
        @Parameter(description = "Конец периода поиска, включительно", schema = Schema(format = "date"))
        @RequestParam(required = false) observedTo: String?,
        @Parameter(description = "Код района в обследовании от 1 до 6")
        @RequestParam(required = false) districtCode: Int?,
    ): ResponseEntity<PatientCardsPage> {
        val filters = PatientCardFilters(
            importId = importId,
            patientCode = patientCode,
            imported = imported,
            observedFrom = observedFrom?.let { ExaminationFields.parseDate("observedFrom", it) },
            observedTo = observedTo?.let { ExaminationFields.parseDate("observedTo", it) },
            districtCode = districtCode,
        )
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(patients.listCards(page, size, sort, filters))
    }

    @Operation(
        summary = "Получить историю обследований пациента",
        description = "Возвращает обследования одной карточки по возрастанию даты начала и ID. Страницы нумеруются с нуля."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Страница обследований", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    ])
    @GetMapping("/{patientCode}/examinations")
    fun history(
        @PathVariable patientCode: String,
        @Parameter(description = "Номер страницы от нуля") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "Размер страницы от 1 до 100") @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<List<ExaminationHistoryItem>> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(patients.history(patientCode, page, size))

    @Operation(
        summary = "Создать карточку пациента",
        description = "Создаёт карточку от имени текущего сотрудника и возвращает её постоянный код."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "201", description = "Карточка создана", useReturnTypeSchema = true),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    ])
    @PostMapping("/cards")
    fun createCard(): ResponseEntity<PatientCardResponse> {
        val login = SecurityContextHolder.getContext().authentication.name
        val patientCode = patients.createCard(login)
        return ResponseEntity.status(HttpStatus.CREATED).body(PatientCardResponse(patientCode))
    }

    @Operation(
        summary = "Добавить обследование к карточке пациента",
        description = "Сохраняет обследование от имени текущего сотрудника. Передайте patientCode и либо examinationDate, либо обе границы periodStart и periodEnd. Формат даты YYYY-MM-DD."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Обследование сохранено, тело ответа отсутствует", content = [Content()]),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    ])
    @PostMapping
    fun appendExamination(@RequestBody request: ManualExaminationRequest): ResponseEntity<Void> {
        val login = SecurityContextHolder.getContext().authentication.name
        patients.append(request, login)
        return ResponseEntity.ok().build()
    }
}
