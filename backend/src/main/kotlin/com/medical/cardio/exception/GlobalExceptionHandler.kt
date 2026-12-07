package com.medical.cardio.exception

import com.medical.cardio.dto.FieldErrorDetail
import com.medical.cardio.service.ExaminationFieldException
import com.medical.cardio.service.ExaminationRevisionConflictException
import com.medical.cardio.service.upload.ImportFileException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.http.CacheControl
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

@RestControllerAdvice
class GlobalExceptionHandler : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest
    ): ResponseEntity<Any>? {
        val errors = when {
            ex is MethodArgumentNotValidException ->
                ex.bindingResult.fieldErrors.map {
                    FieldErrorDetail(it.field, it.defaultMessage ?: "Некорректное значение")
                } + ex.bindingResult.globalErrors.map {
                    FieldErrorDetail("_global", it.defaultMessage ?: "Некорректные данные")
                }
            ex is HandlerMethodValidationException && !ex.isForReturnValue ->
                ex.parameterValidationResults.flatMap { result ->
                    val field = result.methodParameter.parameterName
                        ?: "arg${result.methodParameter.parameterIndex}"
                    result.resolvableErrors.map {
                        FieldErrorDetail(field, it.defaultMessage ?: "Некорректное значение")
                    }
                }
            else -> null
        }
        val problem = if (errors != null) {
            ApiProblem.create(
                HttpStatus.BAD_REQUEST, "urn:cardiocenter:problem:validation",
                "Ошибка валидации", "Исправьте отмеченные поля.", ApiProblem.VALIDATION_ERROR, errors
            )
        } else {
            ApiProblem.forStatus(statusCode)
        }

        if (statusCode.is5xxServerError) {
            log.error("MVC request failed with status {}", statusCode.value(), ex)
        } else {
            log.warn("MVC request rejected: {}, status {}", ex.javaClass.simpleName, statusCode.value())
        }
        return super.handleExceptionInternal(ex, problem, headers, statusCode, request)
    }

    @ExceptionHandler(ExaminationFieldException::class)
    internal fun handleExaminationField(exception: ExaminationFieldException): ProblemDetail =
        ApiProblem.create(
            HttpStatus.BAD_REQUEST, "urn:cardiocenter:problem:validation", "Ошибка валидации",
            "Исправьте отмеченные поля.", ApiProblem.VALIDATION_ERROR,
            listOf(FieldErrorDetail(exception.field, exception.message.orEmpty())),
        )

    @ExceptionHandler(ExaminationRevisionConflictException::class)
    internal fun handleExaminationRevisionConflict(): ProblemDetail =
        ApiProblem.create(
            HttpStatus.CONFLICT, "urn:cardiocenter:problem:examination-revision", "Версия обследования изменилась",
            "Загрузите актуальное обследование и повторите правку.", "EXAMINATION_REVISION_CONFLICT",
        )

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(): ProblemDetail {
        log.warn("Request rejected: IllegalArgumentException")
        return ApiProblem.forStatus(HttpStatus.BAD_REQUEST)
    }

    @ExceptionHandler(NoSuchElementException::class)
    fun handleNotFound(): ProblemDetail {
        log.warn("Requested resource not found")
        return ApiProblem.forStatus(HttpStatus.NOT_FOUND)
    }

    @ExceptionHandler(ImportFileException::class)
    internal fun handleImportFile(exception: ImportFileException): ProblemDetail {
        val status = when (exception.code) {
            "IMPORT_TOO_LARGE" -> HttpStatus.PAYLOAD_TOO_LARGE
            "IMPORT_UNSUPPORTED_FORMAT" -> HttpStatus.UNSUPPORTED_MEDIA_TYPE
            "IMPORT_DUPLICATE", "IMPORT_KEY_CONFLICT" -> HttpStatus.CONFLICT
            "IMPORT_QUEUE_FULL" -> HttpStatus.TOO_MANY_REQUESTS
            else -> HttpStatus.BAD_REQUEST
        }
        return ApiProblem.create(
            status, "urn:cardiocenter:problem:patient-import", "Запрос импорта отклонён",
            exception.message.orEmpty(), exception.code,
        )
    }

    @ExceptionHandler(InvalidRefreshTokenException::class)
    fun handleInvalidRefresh(): ProblemDetail {
        log.warn("Refresh session rejected")
        return ApiProblem.create(
            HttpStatus.UNAUTHORIZED, "urn:cardiocenter:problem:invalid-refresh-token",
            "Сессия недействительна", "Войдите в систему снова.", ApiProblem.REFRESH_TOKEN_INVALID
        )
    }

    @ExceptionHandler(LoginRateLimitExceededException::class)
    fun handleLoginRateLimitExceeded(
        ex: LoginRateLimitExceededException,
    ): ResponseEntity<ProblemDetail> {
        log.warn("Login rate limit exceeded")

        val problem = ApiProblem.create(
            status = HttpStatus.TOO_MANY_REQUESTS,
            type = "urn:cardiocenter:problem:login-rate-limit",
            title = "Слишком много попыток входа",
            detail = "Повторите попытку позже",
            code = ApiProblem.LOGIN_RATE_LIMIT_EXCEEDED,
        )

        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, ex.retryAfterSeconds.toString())
            .cacheControl(CacheControl.noStore())
            .body(problem)
    }

    @ExceptionHandler(LoginRateLimitUnavailableException::class)
    fun handleLoginRateLimitUnavailable(
        ex: LoginRateLimitUnavailableException,
    ): ResponseEntity<ProblemDetail> {
        log.error("Login rate limit check is unavailable", ex)

        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .cacheControl(CacheControl.noStore())
            .body(ApiProblem.forStatus(HttpStatus.SERVICE_UNAVAILABLE))
    }

    @ExceptionHandler(AuthenticationException::class)
    fun handleLoginFailure(): ProblemDetail {
        log.warn("Login failed")
        return ApiProblem.create(
            HttpStatus.UNAUTHORIZED, "urn:cardiocenter:problem:authentication",
            "Ошибка входа", "Не удалось войти. Проверьте email и пароль.", ApiProblem.UNAUTHORIZED
        )
    }

    @ExceptionHandler(AccessDeniedException::class)
    fun handleAccessDenied(): ProblemDetail = ApiProblem.forStatus(HttpStatus.FORBIDDEN)

    @ExceptionHandler(MlServiceException::class)
    fun handleMlService(ex: MlServiceException): ProblemDetail {
        log.error("ML service operation failed", ex)
        return ApiProblem.create(
            HttpStatus.BAD_GATEWAY, "urn:cardiocenter:problem:ml-service",
            "Ошибка ML-сервиса", "Не удалось выполнить операцию ML-сервиса.", ApiProblem.ML_SERVICE_ERROR
        )
    }

    @ExceptionHandler(MlRetrainRejectedException::class)
    fun handleMlRetrainRejected(ex: MlRetrainRejectedException): ProblemDetail {
        log.warn("ML retraining rejected with status {}", ex.status.value())
        val (code, detail) = when (ex.status) {
            HttpStatus.CONFLICT -> "ML_RETRAIN_BUSY" to "Переобучение уже выполняется. Дождитесь завершения."
            HttpStatus.PAYLOAD_TOO_LARGE -> "ML_DATASET_TOO_LARGE" to "CSV превышает допустимый размер ML-сервиса."
            else -> "ML_DATASET_INVALID" to "CSV не соответствует схеме ML. Проверьте столбцы и значения."
        }
        return ApiProblem.create(
            ex.status, "urn:cardiocenter:problem:ml-retrain", "Переобучение отклонено", detail, code
        )
    }

    @ExceptionHandler(Exception::class)
    fun handleUnexpected(ex: Exception): ProblemDetail {
        log.error("Unexpected request failure", ex)
        return ApiProblem.forStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    }
}
