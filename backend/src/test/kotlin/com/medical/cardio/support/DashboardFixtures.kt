package com.medical.cardio.support

import com.medical.cardio.repository.DashboardRepository
import org.mockito.kotlin.whenever

internal fun DashboardRepository.givenTotals(
    modelKind: String,
    total: Long = 0,
    averageAge: Double? = null,
    diagnosed: Long = 0,
    filledLabs: Map<String, Long> = emptyMap(),
) {
    whenever(summary(modelKind)).thenReturn(mapOf("total" to total, "average_age" to averageAge, "diagnosed" to diagnosed))
    val labFields = listOf("glucose", "cholesterol", "hdl_cholesterol", "ldl_cholesterol", "triglycerides")
    whenever(labCoverage(modelKind)).thenReturn(labFields.associateWith { filledLabs[it] ?: 0L })
}
