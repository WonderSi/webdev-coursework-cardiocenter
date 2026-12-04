package com.medical.cardio.controller

import com.medical.cardio.dto.ManualExaminationRequest
import com.medical.cardio.service.ExaminationService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@Tag(name = "Клинические данные", description = "Работа с клиническим датасетом. Доступ DOCTOR и SUPER_ADMIN.")
@SecurityRequirement(name = "cookieAuth")
@RestController
@RequestMapping("/api/admin/patients")
internal class PatientController(
    private val examinations: ExaminationService,
) {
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
        examinations.append(request, login)
        return ResponseEntity.ok().build()
    }
}
