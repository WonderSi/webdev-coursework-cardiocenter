package com.medical.cardio.dto

import java.util.UUID

enum class PatientImportStatus { QUEUED, RUNNING, SUCCEEDED, FAILED }

data class PatientImportJobResponse(
    val jobId: UUID,
    val status: PatientImportStatus,
    val importId: Long? = null,
    val report: PatientImportReport? = null,
)

data class PatientImportReport(
    val code: String,
    val message: String,
    val totalRows: Int,
    val savedRows: Int = 0,
    val errors: List<PatientImportError> = emptyList(),
    val errorsTruncated: Boolean = false,
)

data class PatientImportError(val row: Int, val field: String, val reason: String)
