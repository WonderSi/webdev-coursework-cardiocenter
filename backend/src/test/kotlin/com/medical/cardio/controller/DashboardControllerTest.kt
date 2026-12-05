package com.medical.cardio.controller

import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.Role
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.support.ControllerTestBase
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get

class DashboardControllerTest : ControllerTestBase() {
    @Autowired private lateinit var users: EmployeeRepository
    private lateinit var user: EmployeeEntity

    @BeforeEach
    fun createUser() {
        user = users.save(EmployeeEntity(
            displayName = "Test Doctor", login = "dashboard-http@test.invalid", passwordHash = "unused-test-hash",
            permissions = mutableSetOf(EmployeePermission.VIEW_ANALYTICS),
        ))
    }

    @AfterEach
    fun deleteUser() {
        fixtureJdbc.update("DELETE FROM examinations WHERE recorded_by = ?", user.id)
        fixtureJdbc.update("DELETE FROM patients WHERE created_by = ?", user.id)
        deleteEmployee(user)
    }

    @Test
    fun `default dashboard counts single day examinations and preserves missing measurements`() {
        insertExaminations()

        mockMvc.get("/api/admin/dashboard") { cookie(authCookie(user)) }.andExpect {
            status { isOk() }
            jsonPath("$.modelKind") { value("city") }
            jsonPath("$.totalRecords") { value(3) }
            jsonPath("$.averageAge") { value(45.0) }
            jsonPath("$.genderDistribution[?(@.name == 'Нет данных')].count") { value(1) }
            jsonPath("$.bmi.length()") { value(5) }
            jsonPath("$.bmi[?(@.name == 'Нормальный')].count") { value(1) }
            jsonPath("$.bmi[?(@.name == 'Нет данных')].count") { value(2) }
            jsonPath("$.ageGender.length()") { value(6) }
            jsonPath("$.ageGender[1].maleCount") { value(1) }
            jsonPath("$.ageGender[5].femaleCount") { value(0) }
            jsonPath("$.ageGender[3].maleCount") { value(0) }
            jsonPath("$.ageGender[3].femaleCount") { value(0) }
            jsonPath("$.alcohol[?(@.name == 'Никогда не употреблял')].count") { value(1) }
            jsonPath("$.alcohol[?(@.name == 'Употреблял ранее')].count") { value(1) }
            jsonPath("$.professions[?(@.name == 'Военнослужащие')].count") { value(1) }
            jsonPath("$.districts[?(@.name == 'Сельская местность')].count") { value(3) }
            jsonPath("$.lungDisease.length()") { value(3) }
            jsonPath("$.lungDisease[?(@.name == 'Да')].count") { value(1) }
            jsonPath("$.lungDisease[?(@.name == 'Нет')].count") { value(1) }
            jsonPath("$.lungDisease[?(@.name == 'Нет данных')].count") { value(1) }
            jsonPath("$.labCoverage.length()") { value(5) }
            jsonPath("$.labCoverage[?(@.field == 'glucose')].filledCount") { value(2) }
            jsonPath("$.labCoverage[?(@.field == 'glucose')].missingCount") { value(1) }
            jsonPath("$.labCoverage[?(@.field == 'glucose')].percent") { value(66.7) }
            jsonPath("$.labCoverage[?(@.field == 'ldl_cholesterol')].filledCount") { value(1) }
            jsonPath("$.diagnosedRecords") { value(0) }
            jsonPath("$.recordedDiagnoses.length()") { value(0) }
            jsonPath("$.genderDiagnoses") { doesNotExist() }
            jsonPath("$.healthyCount") { doesNotExist() }
        }
    }

    @Test
    fun `region counts period summaries and unknown record type is rejected`() {
        insertExaminations()

        mockMvc.get("/api/admin/dashboard?modelKind=region") { cookie(authCookie(user)) }.andExpect {
            status { isOk() }
            jsonPath("$.modelKind") { value("region") }
            jsonPath("$.totalRecords") { value(1) }
            jsonPath("$.averageAge") { value(65.0) }
            jsonPath("$.genderDistribution[0].name") { value("Женский") }
            jsonPath("$.ageGender[4].femaleCount") { value(1) }
            jsonPath("$.alcohol[0].name") { value("Употребляю") }
            jsonPath("$.districts[0].name") { value("Сельская местность") }
            jsonPath("$.labCoverage[?(@.field == 'glucose')].filledCount") { value(0) }
            jsonPath("$.labCoverage[?(@.field == 'triglycerides')].filledCount") { value(1) }
        }
        mockMvc.get("/api/admin/dashboard?modelKind=unknown") { cookie(authCookie(user)) }.andExpect {
            status { isBadRequest() }
        }
    }

    @Test
    fun `anonymous request requires authentication`() {
        mockMvc.get("/api/admin/dashboard").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `super admin does not need explicit dashboard grant`() {
        val admin = users.save(EmployeeEntity(
            displayName = "Test Super Admin", login = "dashboard-super@test.invalid",
            passwordHash = "unused-test-hash", role = Role.SUPER_ADMIN,
        ))
        try {
            mockMvc.get("/api/admin/dashboard?modelKind=region") { cookie(authCookie(admin)) }
                .andExpect { status { isOk() } }
        } finally { deleteEmployee(admin) }
    }

    private fun insertExaminations() {
        val patientId = fixtureJdbc.queryForObject(
            "INSERT INTO patients (patient_code, created_by) VALUES ('dashboard-test-patient', ?) RETURNING id",
            Long::class.javaObjectType,
            user.id,
        )
        fixtureJdbc.update("""
            INSERT INTO examinations (
                patient_id, recorded_by, observed_from, observed_to, age_years, gender_code,
                district_code, profession_code, alcohol_code, chronic_lung_disease, height_cm, weight_kg,
                glucose_mmol_l, cholesterol_mmol_l, hdl_mmol_l, ldl_mmol_l, triglycerides_mmol_l
            ) VALUES
                (?, ?, DATE '2025-01-03', DATE '2025-01-03', 35, 1, 6, 10, 0, TRUE, 180, 72, 0, 5, 1, 3, NULL),
                (?, ?, DATE '2025-02-05', DATE '2025-02-05', NULL, 2, 6, NULL, 1, FALSE, 170, NULL, 5, NULL, NULL, NULL, NULL),
                (?, ?, DATE '2025-03-08', DATE '2025-03-08', 55, NULL, 6, 11, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL),
                (?, ?, DATE '2025-01-01', DATE '2025-03-31', 65, 2, 6, 11, 2, FALSE, 170, 70, NULL, NULL, NULL, NULL, 1)
        """.trimIndent(), patientId, user.id, patientId, user.id, patientId, user.id, patientId, user.id)
    }
}
