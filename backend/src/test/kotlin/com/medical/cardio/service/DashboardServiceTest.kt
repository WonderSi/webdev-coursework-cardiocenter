package com.medical.cardio.service

import com.medical.cardio.dto.DashboardAgeGroup
import com.medical.cardio.dto.DashboardCategory
import com.medical.cardio.repository.DashboardAgeCount
import com.medical.cardio.repository.DashboardCount
import com.medical.cardio.repository.DashboardRepository
import com.medical.cardio.support.givenTotals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardServiceTest {
    private val repository = mock<DashboardRepository>()
    private val dashboard = DashboardService(repository)

    @Test
    fun `empty model has zero counts and no invented diagnosis status`() {
        repository.givenTotals("city")

        val result = dashboard.getStats()
        assertEquals(0L, result.totalRecords)
        assertNull(result.averageAge)
        assertEquals(0L, result.diagnosedRecords)
        assertTrue(result.recordedDiagnoses.isEmpty())
        assertEquals(5, result.bmi.size)
        assertTrue(result.bmi.all { it.count == 0L && it.percent == 0.0 })
        assertTrue(result.labCoverage.all { it.filledCount == 0L && it.missingCount == 0L && it.percent == 0.0 })
    }

    @Test
    fun `stats use the selected model and derive coverage from recorded observations`() {
        repository.givenTotals("city", total = 4, averageAge = 45.0, diagnosed = 1, filledLabs = mapOf("glucose" to 3))
        repository.givenTotals("region", total = 5, averageAge = 60.0)
        whenever(repository.recordedDiagnoses("city")).thenReturn(listOf(DashboardCount("Диагноз", 1)))
        whenever(repository.byGender("city")).thenReturn(listOf(DashboardCount("Мужской", 4)))
        whenever(repository.byGender("region")).thenReturn(listOf(DashboardCount("Женский", 5)))

        val city = dashboard.getStats("city")
        assertEquals(4L, city.totalRecords)
        assertEquals(45.0, city.averageAge)
        assertEquals(1L, city.diagnosedRecords)
        assertEquals(listOf(DashboardCategory("Диагноз", 1, 25.0)), city.recordedDiagnoses)
        assertEquals(listOf(DashboardCategory("Мужской", 4, 100.0)), city.genderDistribution)
        val glucose = city.labCoverage.single { it.field == "glucose" }
        assertEquals(3L, glucose.filledCount)
        assertEquals(1L, glucose.missingCount)
        assertEquals(75.0, glucose.percent)

        val region = dashboard.getStats("region")
        assertEquals(5L, region.totalRecords)
        assertEquals(listOf(DashboardCategory("Женский", 5, 100.0)), region.genderDistribution)
        assertEquals(0L, region.diagnosedRecords)
    }

    @Test
    fun `missing BMI and small profession groups are displayed in their categories`() {
        repository.givenTotals("city", total = 4)
        whenever(repository.byBmi("city")).thenReturn(listOf(DashboardCount("Нет данных", 3), DashboardCount("Нормальный", 1)))
        whenever(repository.byProfession("city")).thenReturn(listOf(DashboardCount("Группа", 1), DashboardCount("Нет данных", 3)))
        whenever(repository.byAgeAndGender("city")).thenReturn(listOf(DashboardAgeCount("30–39", "Женский", 1)))

        val result = dashboard.getStats()
        assertEquals(DashboardCategory("Нет данных", 3, 75.0), result.bmi.last())
        assertEquals(0L, result.bmi.single { it.name == "Ожирение" }.count)
        assertEquals(listOf(DashboardCategory("Группа", 1, 25.0), DashboardCategory("Нет данных", 3, 75.0)), result.professions)
        assertEquals(DashboardAgeGroup("30–39", 0, 1), result.ageGender[1])
    }

    @Test
    fun `unknown dashboard model is rejected`() {
        assertFailsWith<IllegalArgumentException> { dashboard.getStats("unknown") }
    }
}
