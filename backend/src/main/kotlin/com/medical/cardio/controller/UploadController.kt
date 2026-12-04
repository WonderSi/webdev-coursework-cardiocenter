package com.medical.cardio.controller

import com.medical.cardio.dto.PatientImportJobResponse
import com.medical.cardio.service.upload.ImportTemplate
import com.medical.cardio.service.upload.PatientImportService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.net.URI
import java.util.UUID

@Tag(name = "Импорт данных", description = "Загрузка клинического датасета. Доступ DOCTOR и SUPER_ADMIN.")
@SecurityRequirement(name = "cookieAuth")
@RestController
@RequestMapping("/api/admin/upload")
internal class UploadController(
    private val imports: PatientImportService,
    private val template: ImportTemplate,
) {

    @Operation(
        summary = "Поставить файл в очередь импорта",
        description = "Принимает CSV, XLS или XLSX до 10 МБ. Статус и отчёт доступны по ID задачи. Валидный файл сохраняется целиком."
    )
    @ApiResponses(value = [
        ApiResponse(responseCode = "202", description = "Задача поставлена в очередь", useReturnTypeSchema = true),
        ApiResponse(responseCode = "400", ref = "#/components/responses/BadRequest"),
        ApiResponse(responseCode = "413", ref = "#/components/responses/PayloadTooLarge"),
        ApiResponse(responseCode = "415", ref = "#/components/responses/UnsupportedMediaType"),
        ApiResponse(responseCode = "409", ref = "#/components/responses/ImportConflict"),
        ApiResponse(responseCode = "429", ref = "#/components/responses/ImportQueueFull"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    ])
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun upload(
        @Parameter(description = "Файл CSV, XLS или XLSX, до 10 МБ", required = true)
        @RequestParam("file") file: MultipartFile,
        @Parameter(description = "Кодировка CSV. Поддерживаются UTF-8 по умолчанию и Windows-1251.")
        @RequestParam(required = false) encoding: String?,
        @Parameter(description = "Повторный запрос с тем же ключом и файлом возвращает ID существующей задачи.")
        @RequestHeader(name = "Idempotency-Key", required = false) key: String?,
    ): ResponseEntity<PatientImportJobResponse> {
        val result = imports.submit(file, SecurityContextHolder.getContext().authentication.name, encoding, key)
        return ResponseEntity.accepted().location(URI.create("/api/admin/upload/jobs/${result.jobId}"))
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(result)
    }

    @Operation(summary = "Получить статус и отчёт импорта")
    @ApiResponses(value = [
        ApiResponse(responseCode = "200", description = "Статус задачи", useReturnTypeSchema = true),
        ApiResponse(responseCode = "404", ref = "#/components/responses/NotFound"),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    ])
    @GetMapping("/jobs/{id}")
    fun getJob(@PathVariable id: UUID): ResponseEntity<PatientImportJobResponse> =
        ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(imports.get(id, SecurityContextHolder.getContext().authentication.name))

    @Operation(
        summary = "Скачать шаблон импорта",
        description = "Одна строка соответствует обследованию. Строки с одинаковым file_patient_key в файле создают одну карточку."
    )
    @ApiResponses(value = [
        ApiResponse(
            responseCode = "200",
            description = "Файл XLSX",
            content = [
                Content(
                    mediaType = "application/octet-stream",
                    schema = Schema(type = "string", format = "binary")
                )
            ],
            headers = [
                Header(
                    name = "Content-Disposition",
                    description = "Имя файла для скачивания",
                    schema = Schema(type = "string")
                )
            ]
        ),
        ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized"),
        ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    ])
    @GetMapping("/template")
    fun downloadTemplate(): ResponseEntity<ByteArray> {
        val bytes = template.generate()
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"patients_template.xlsx\"")
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .body(bytes)
    }
}
