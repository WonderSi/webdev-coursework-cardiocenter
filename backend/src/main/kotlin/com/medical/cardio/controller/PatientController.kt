package com.medical.cardio.controller

import com.medical.cardio.dto.ExaminationEditRequest
import com.medical.cardio.dto.ExaminationHistoryItem
import com.medical.cardio.dto.ManualExaminationRequest
import com.medical.cardio.dto.PatientCardFilters
import com.medical.cardio.dto.PatientCardListItem
import com.medical.cardio.dto.PatientCardResponse
import com.medical.cardio.dto.PatientCardsPage
import com.medical.cardio.service.ExaminationFields
import com.medical.cardio.service.PatientService
import com.medical.cardio.service.invalidExaminationField
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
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

    @Operation(summary = "Получить карточку пациента", description = "Возвращает постоянный код и сведения о создании карточки.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Карточка пациента", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
    ])
    @GetMapping("/{patientCode}")
    fun getCard(@PathVariable patientCode: String): ResponseEntity<PatientCardListItem> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(patients.getCard(patientCode))

    @Operation(summary = "Архивировать карточку пациента", description = "Доступно только SUPER_ADMIN. Карточка и её обследования исключаются из рабочих выборок.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "204", description = "Карточка архивирована", content = [Content()]),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
    ])
    @DeleteMapping("/{patientCode}")
    fun archiveCard(@PathVariable patientCode: String): ResponseEntity<Void> {
        val editor = SecurityContextHolder.getContext().authentication.name
        patients.archiveCard(patientCode, editor)
        return ResponseEntity.noContent().build()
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

    @Operation(summary = "Получить обследование", description = "Возвращает поля и актуальную версию одного обследования выбранной карточки.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Обследование", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
    ])
    @GetMapping("/{patientCode}/examinations/{examinationId}")
    fun getExamination(@PathVariable patientCode: String, @PathVariable examinationId: Long): ResponseEntity<ExaminationHistoryItem> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(patients.getExamination(patientCode, examinationId))

    @Operation(summary = "Архивировать обследование", description = "Доступно только SUPER_ADMIN. Обследование исключается из истории и рабочих выборок.")
    @ApiResponses(value = [
        ApiResponse(responseCode = "204", description = "Обследование архивировано", content = [Content()]),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
    ])
    @DeleteMapping("/{patientCode}/examinations/{examinationId}")
    fun archiveExamination(
        @PathVariable patientCode: String,
        @PathVariable examinationId: Long,
    ): ResponseEntity<Void> {
        val editor = SecurityContextHolder.getContext().authentication.name
        patients.archiveExamination(patientCode, examinationId, editor)
        return ResponseEntity.noContent().build()
    }

    @Operation(
        summary = "Исправить существующее обследование",
        description = "Передайте revision из истории и только изменяемые поля в changes. " +
            "Дату заменяют через examinationDate или через обе границы periodStart и periodEnd. " +
            "Если версия записи изменилась, заново загрузите историю."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Обследование с актуальной версией", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
        ApiResponse(responseCode = "409", ref = "#/components/responses/ExaminationRevisionConflict"),
    ])
    @PatchMapping("/{patientCode}/examinations/{examinationId}", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun editExamination(
        @PathVariable patientCode: String,
        @PathVariable examinationId: Long,
        @RequestBody request: ExaminationEditRequest,
    ): ResponseEntity<ExaminationHistoryItem> {
        val editor = SecurityContextHolder.getContext().authentication.name
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(patients.editExamination(patientCode, examinationId, request, editor))
    }

    @Operation(
        summary = "Создать карточку пациента",
        description = "Принимает запрос без тела, создаёт карточку от имени текущего сотрудника и возвращает её постоянный код."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Карточка создана", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound")
    ])
    @PostMapping
    fun createCard(@Parameter(hidden = true) request: HttpServletRequest): ResponseEntity<PatientCardResponse> {
        if (request.inputStream.read() != -1) {
            invalidExaminationField("body", "Для создания карточки отправьте запрос без тела.")
        }
        val login = SecurityContextHolder.getContext().authentication.name
        val patientCode = patients.createCard(login)
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(PatientCardResponse(patientCode))
    }

    @Operation(
        summary = "Добавить обследование к карточке пациента",
        description = "Код карточки указывается в адресе. В теле передайте examinationDate или обе границы periodStart и periodEnd. Формат даты YYYY-MM-DD."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Обследование сохранено, тело ответа отсутствует", content = [Content()]),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    ])
    @PostMapping("/{patientCode}/examinations", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun appendExamination(
        @PathVariable patientCode: String,
        @RequestBody request: ManualExaminationRequest,
    ): ResponseEntity<Void> {
        val login = SecurityContextHolder.getContext().authentication.name
        patients.append(patientCode, request, login)
        return ResponseEntity.ok().build()
    }
}
