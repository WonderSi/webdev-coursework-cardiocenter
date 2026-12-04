package com.medical.cardio

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.repository.EmployeeRepository
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CardioApplicationTests : BaseIntegrationTest() {
    @LocalServerPort private var port: Int = 0
    @Autowired private lateinit var employees: EmployeeRepository
    @Autowired private lateinit var passwords: PasswordEncoder
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var json: ObjectMapper
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    @Test
    fun `application starts with Flyway and serves a patient workflow over HTTP`() {
        val password = "SyntheticSmokePassword!"
        val employee = employees.save(EmployeeEntity(
            displayName = "Test Doctor",
            login = "startup-smoke@example.invalid",
            passwordHash = passwords.encode(password),
            permissions = mutableSetOf(EmployeePermission.EDIT_PATIENTS, EmployeePermission.VIEW_PATIENTS),
        ))

        try {
            val login = post("/api/auth/login", mapOf("email" to employee.login, "password" to password))
            assertEquals(200, login.statusCode())
            val accessCookie = login.headers().allValues("Set-Cookie")
                .single { it.startsWith("access_token=") }.substringBefore(';')
            val card = post("/api/admin/patients/cards", cookie = accessCookie)
            assertEquals(201, card.statusCode())
            val code = json.readTree(card.body()).path("patientCode").asText()
            assertTrue(code.startsWith("P-"))

            val exam = post("/api/admin/patients", mapOf(
                "patientCode" to code, "examinationDate" to "2026-03-01", "age" to 45, "gender" to 1,
                "region" to 2, "profession" to 3, "alcohol" to 1, "chronicLungDisease" to 0,
                "height" to 175, "weight" to 76,
            ), accessCookie)
            assertEquals(200, exam.statusCode())

            val history = http.send(
                request("/api/admin/patients/$code/examinations").header("Cookie", accessCookie).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, history.statusCode())
            val record = json.readTree(history.body()).single()
            assertEquals("2026-03-01", record.path("examinationDate").asText())
            assertEquals(76, record.path("weight").asInt())
        } finally {
            jdbc.update("DELETE FROM examinations WHERE recorded_by = ?", employee.id)
            jdbc.update("DELETE FROM patients WHERE created_by = ?", employee.id)
            jdbc.update("DELETE FROM employee_sessions WHERE employee_id = ?", employee.id)
            employees.deleteById(employee.id)
        }
    }

    private fun post(path: String, body: Map<String, Any>? = null, cookie: String? = null): HttpResponse<String> {
        val builder = request(path)
        if (cookie != null) builder.header("Cookie", cookie)
        val payload = if (body == null) HttpRequest.BodyPublishers.noBody() else {
            builder.header("Content-Type", "application/json")
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))
        }
        return http.send(builder.POST(payload).build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun request(path: String): HttpRequest.Builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(10))
}
