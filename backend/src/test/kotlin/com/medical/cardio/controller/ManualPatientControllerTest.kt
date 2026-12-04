package com.medical.cardio.controller

import com.medical.cardio.entity.AdminUserEntity
import com.medical.cardio.entity.Role
import com.medical.cardio.repository.AdminUserRepository
import com.medical.cardio.repository.PatientRepository
import com.medical.cardio.support.ControllerTestBase
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.cache.CacheManager
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.post
import org.junit.jupiter.api.Assertions.*

class ManualPatientControllerTest : ControllerTestBase() {

    @Autowired
    private lateinit var adminUserRepository: AdminUserRepository

    @Autowired
    private lateinit var patientRepository: PatientRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired private lateinit var objectMapper: ObjectMapper
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var cacheManager: CacheManager

    private lateinit var testUser: AdminUserEntity

    @BeforeEach
    fun setUp() {
        cacheManager.getCache("dashboard-stats")?.clear()
        testUser = adminUserRepository.save(
            AdminUserEntity(
                email = "upload-test@cardio.ru",
                passwordHash = passwordEncoder.encode("ValidPass@2000"),
                role = Role.DOCTOR,
                allowedSections = mutableSetOf(
                    com.medical.cardio.entity.AdminSection.UPLOAD_DATA,
                    com.medical.cardio.entity.AdminSection.DASHBOARDS
                )
            )
        )
    }

    @AfterEach
    fun tearDown() {
        // Delete patients first (diagnoses cascade via ON DELETE CASCADE), then the admin user
        patientRepository.deleteAll()
        adminUserRepository.delete(testUser)
    }

    @Test
    fun `manual city and region preserve model fields and use new profession codes`() {
        for ((kind, year, district) in listOf(Triple("city", 2021, 6), Triple("region", null, 1))) {
            val body = validPatient() + mapOf("modelKind" to kind, "year" to year, "region" to district)
            mockMvc.post("/api/admin/patients") {
                cookie(authCookie(testUser))
                contentType = MediaType.APPLICATION_JSON
                content = objectMapper.writeValueAsString(body)
            }.andExpect { status { isOk() } }
        }
        val rows = jdbc.queryForList("""
            SELECT p.model_kind, p.model_year, p.chronic_lung_disease, v.code, g.name, v.value
            FROM patients p JOIN glossary_values v ON v.id = p.profession_id
            JOIN glossaries g ON g.id = v.glossary_id WHERE p.creator_id = ? ORDER BY p.id
        """.trimIndent(), testUser.id)
        assertEquals(2, rows.size)
        assertEquals("city", rows[0]["model_kind"])
        assertEquals(2021, rows[0]["model_year"])
        assertEquals("region", rows[1]["model_kind"])
        assertNull(rows[1]["model_year"])
        rows.forEach { row ->
            assertEquals(0, row["chronic_lung_disease"])
            assertEquals(1, row["code"])
            assertEquals("profession", row["name"])
            assertEquals("Руководители и представители власти", row["value"])
        }
        assertEquals(13L, jdbc.queryForObject("""
            SELECT COUNT(*) FROM glossary_values v JOIN glossaries g ON g.id = v.glossary_id
            WHERE g.name = 'profession'
        """.trimIndent(), Long::class.java))
    }

    @Test
    fun `manual input rejects invalid observations without saving them`() {
        val invalid = listOf(
            validPatient() - "chronicLungDisease",
            validPatient() + ("chronicLungDisease" to 2),
            validPatient() + ("year" to 2013),
            validPatient() + ("year" to 2017),
            validPatient() + ("year" to 2019),
            validPatient() + ("year" to 2020),
            validPatient() + ("modelKind" to "region"),
            validPatient() + ("modelKind" to "other"),
            validPatient() + ("profession" to 14),
            validPatient() - "profession",
            validPatient() + ("alcohol" to 0),
            validPatient() + ("region" to 7),
            validPatient() - "height",
            validPatient() + ("weight" to 0),
            validPatient() + ("age" to 10),
            validPatient() + ("glucose" to -1),
            validPatient() + ("cholesterol" to "NaN"),
            validPatient() + ("triglycerides" to 10000)
        )
        for (body in invalid) {
            mockMvc.post("/api/admin/patients") {
                cookie(authCookie(testUser))
                contentType = MediaType.APPLICATION_JSON
                content = objectMapper.writeValueAsString(body)
            }.andExpect { status { isBadRequest() } }
        }
        assertEquals(0, patientRepository.count())
    }

    @Test
    fun `city without year defaults to 2021 in manual input`() {
        for (body in listOf(validPatient() - "year", validPatient() + ("year" to null))) {
            mockMvc.post("/api/admin/patients") {
                cookie(authCookie(testUser))
                contentType = MediaType.APPLICATION_JSON
                content = objectMapper.writeValueAsString(body)
            }.andExpect { status { isOk() } }
        }
        assertEquals(listOf(2021, 2021), jdbc.queryForList(
            "SELECT model_year FROM patients WHERE creator_id = ? ORDER BY id", Int::class.java, testUser.id))
    }

    private fun validPatient(): Map<String, Any?> = mapOf(
        "modelKind" to "city", "year" to 2021, "chronicLungDisease" to 0,
        "gender" to 1, "age" to 45, "height" to 175, "weight" to 80,
        "alcohol" to 1, "profession" to 1, "region" to 5
    )

    @Test
    fun `database requires current model fields and rejects invalid combinations`() {
        val gender = jdbc.queryForObject("""
            SELECT v.id FROM glossary_values v JOIN glossaries g ON g.id = v.glossary_id
            WHERE g.name = 'gender' AND v.code = 1
        """.trimIndent(), Long::class.java)
        val profession = jdbc.queryForObject("""
            SELECT v.id FROM glossary_values v JOIN glossaries g ON g.id = v.glossary_id
            WHERE g.name = 'profession' AND v.code = 1
        """.trimIndent(), Long::class.java)
        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update("INSERT INTO patients (creator_id, gender_id, age, profession_id) VALUES (?, ?, ?, ?)",
                testUser.id, gender, 45, profession)
        }
        jdbc.update("""
            INSERT INTO patients (creator_id, gender_id, age, profession_id, model_kind, chronic_lung_disease)
            VALUES (?, ?, ?, ?, 'region', 0)
        """.trimIndent(), testUser.id, gender, 45, profession)

        val invalid = listOf<Triple<String?, Int?, Int?>>(
            Triple("city", null, 0), Triple("city", 2020, 0), Triple("region", 2021, 0),
            Triple("other", null, 0), Triple("region", null, null),
            Triple(null, 2021, null), Triple("city", 2017, 2)
        )
        for ((kind, year, lung) in invalid) {
            assertThrows(DataIntegrityViolationException::class.java) {
                jdbc.update("UPDATE patients SET model_kind = ?, model_year = ?, chronic_lung_disease = ? WHERE creator_id = ?",
                    kind, year, lung, testUser.id)
            }
        }
        assertEquals(1, jdbc.update("UPDATE patients SET model_kind = 'city', model_year = 2017, chronic_lung_disease = 1 WHERE creator_id = ?", testUser.id))
        assertEquals(profession, jdbc.queryForObject("SELECT profession_id FROM patients WHERE creator_id = ?", Long::class.java, testUser.id))
    }

}
