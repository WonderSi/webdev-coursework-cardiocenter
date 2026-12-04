package com.medical.cardio.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.BaseIntegrationTest
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.service.upload.ImportJobRepository
import com.medical.cardio.service.upload.ImportStorage
import com.medical.cardio.service.upload.ImportTemplate
import com.medical.cardio.service.upload.PatientImportService
import com.medical.cardio.service.upload.PatientImportWorker
import com.medical.cardio.service.upload.PatientImportWriter
import jakarta.servlet.http.Cookie
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

@SpringBootTest(classes = [EmployeeAuthIntegrationTest.AuthTestConfiguration::class, PatientImportJobTest.ImportComponents::class])
@ActiveProfiles("employee-web-test")
@AutoConfigureMockMvc
class PatientImportJobTest : BaseIntegrationTest() {
    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var json: ObjectMapper
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var employees: EmployeeRepository
    @Autowired private lateinit var passwords: PasswordEncoder
    @Autowired private lateinit var worker: PatientImportWorker
    @Autowired private lateinit var jobs: ImportJobRepository
    private lateinit var owner: Cookie
    private lateinit var other: Cookie
    private lateinit var reader: Cookie

    @BeforeEach
    fun setUp() {
        owner = login("import-owner@example.invalid", canImport = true)
        other = login("import-other@example.invalid", canImport = true)
        reader = login("import-reader@example.invalid", canImport = false)
    }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM examinations WHERE import_id IS NOT NULL")
        jdbc.update("DELETE FROM patients WHERE import_id IS NOT NULL")
        jdbc.update("DELETE FROM patient_import_jobs")
        jdbc.update("DELETE FROM patient_imports")
        jdbc.update("DELETE FROM employee_sessions WHERE employee_id IN (SELECT id FROM employees WHERE login LIKE 'import-%@example.invalid')")
        jdbc.update("DELETE FROM employee_permissions WHERE employee_id IN (SELECT id FROM employees WHERE login LIKE 'import-%@example.invalid')")
        jdbc.update("DELETE FROM employees WHERE login LIKE 'import-%@example.invalid'")
        Files.newDirectoryStream(directory, "import-*").use { files -> files.forEach { Files.deleteIfExists(it) } }
    }

    @Test
    fun `submission is asynchronous scoped to owner and groups new cards by key`() {
        val bytes = csv(valid, valid.replace("2026-03-01", "2026-04-01"), valid.replace("A-1", "B-2"))
        val id = submit(bytes, key = "upload-first")
        assertEquals(id, submit(bytes, key = "upload-first"))
        mvc.get("/api/admin/upload/jobs/$id") { cookie(other) }.andExpect { status { isNotFound() } }
        mvc.get("/api/admin/upload/jobs/$id") { cookie(reader) }.andExpect { status { isForbidden() } }
        mvc.get("/api/admin/upload/jobs/$id").andExpect { status { isUnauthorized() } }
        assertCounts(0, 0, 0)
        worker.processNext()
        val first = report(id, "SUCCEEDED")
        assertEquals(3, first.path("savedRows").asInt())
        assertCounts(1, 2, 3)
        assertEquals(listOf(2L, 3L, 4L), jdbc.queryForList("SELECT file_row FROM examinations ORDER BY file_row", Long::class.java))
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM examinations e JOIN patients p ON p.id=e.patient_id WHERE p.file_patient_key='A-1'", Long::class.java))
        assertFalse(Files.exists(directory.resolve("import-$id.upload")))
        upload(bytes).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("IMPORT_DUPLICATE") }
        }
        upload(csv(valid), key = "upload-first").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("IMPORT_KEY_CONFLICT") }
        }
    }

    @Test
    fun `validation rejects every row and preserves physical row number`() {
        val id = submit(csv(valid, "", valid.replace("2026-03-01", "2026-02-31")))
        worker.processNext()
        val report = report(id, "FAILED")
        assertEquals("IMPORT_INVALID_ROWS", report.path("code").asText())
        assertEquals(0, report.path("savedRows").asInt())
        assertEquals(4, report.at("/errors/0/row").asInt())
        assertEquals("observed_from", report.at("/errors/0/field").asText())
        assertCounts(0, 0, 0)
    }

    @Test
    fun `rejects invalid submissions and limits rows before saving`() {
        mvc.multipart("/api/admin/upload") {
            file(MockMultipartFile("file", "patients.csv", "text/csv", csv(valid)))
        }.andExpect { status { isUnauthorized() } }
        upload(byteArrayOf()).andExpect { status { isBadRequest() } }
        upload(csv(valid), name = "patients.txt").andExpect { status { isUnsupportedMediaType() } }
        val wrongHeader = submit("not_a_template\n1".toByteArray())
        worker.processNext()
        assertEquals("IMPORT_INVALID_FILE", report(wrongHeader, "FAILED").path("code").asText())
        val oversize = submit(csv(*Array(10_001) { valid }))
        worker.processNext()
        assertEquals("IMPORT_ROW_LIMIT", report(oversize, "FAILED").path("code").asText())
        assertCounts(0, 0, 0)
    }

    @Test
    fun `reads utf8 BOM and explicit Windows 1251 and keeps the keys local to the file`() {
        val cyrillic = valid.replace("A-1", "Анкета")
        val utf8 = submit("\uFEFF".toByteArray() + csv(cyrillic))
        worker.processNext()
        report(utf8, "SUCCEEDED")
        val cp1251 = csv(cyrillic).toString(Charsets.UTF_8).toByteArray(Charset.forName("windows-1251"))
        val wrongEncoding = submit(cp1251)
        worker.processNext()
        report(wrongEncoding, "FAILED")
        val correctEncoding = submit(cp1251, encoding = "windows-1251")
        worker.processNext()
        report(correctEncoding, "SUCCEEDED")
        assertEquals(listOf("Анкета", "Анкета"), jdbc.queryForList("SELECT file_patient_key FROM patients ORDER BY id", String::class.java))
        assertCounts(2, 2, 2)
    }

    @Test
    fun `accepts XLS and generated XLSX and rejects formulas and disguised files`() {
        val template = mvc.get("/api/admin/upload/template") { cookie(owner) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsByteArray
        val xlsx = XSSFWorkbook(template.inputStream()).use { book ->
            val row = book.getSheetAt(0).createRow(1)
            valid.split(',').forEachIndexed { index, value -> row.createCell(index).setCellValue(value) }
            ByteArrayOutputStream().also { book.write(it) }.toByteArray()
        }
        val xlsxJob = submit(xlsx, name = "patients.xlsx")
        worker.processNext()
        report(xlsxJob, "SUCCEEDED")

        fun xls(formula: Boolean) = HSSFWorkbook().use { book ->
            val sheet = book.createSheet("Данные")
            listOf(header, valid).forEachIndexed { index, line ->
                val row = sheet.createRow(index)
                line.split(',').forEachIndexed { column, text -> row.createCell(column).setCellValue(text) }
            }
            if (formula) sheet.getRow(1).getCell(0).cellFormula = "1+2"
            ByteArrayOutputStream().also { book.write(it) }.toByteArray()
        }
        val xlsJob = submit(xls(false), name = "patients.xls")
        worker.processNext()
        report(xlsJob, "SUCCEEDED")
        val formulaJob = submit(xls(true), name = "formula.xls")
        worker.processNext()
        report(formulaJob, "FAILED")
        val disguised = submit(template, name = "patients.csv")
        worker.processNext()
        assertEquals("IMPORT_INVALID_FILE", report(disguised, "FAILED").path("code").asText())
        val injection = submit(csv(valid.replace("A-1", "=2+3")))
        worker.processNext()
        report(injection, "FAILED")
        assertCounts(2, 2, 2)
    }

    @Test
    fun `recovers expired claims and rolls back earlier JDBC batches on a late failure`() {
        val rows = List(251) { index -> valid.replace("A-1", "A-$index") }
            .plus(valid.replace("175,80", "175,99"))
        val id = submit(csv(*rows.toTypedArray()))
        assertEquals(id, jobs.claim()?.id)
        assertEquals(null, jobs.claim())
        jdbc.update("UPDATE patient_import_jobs SET lease_until = now() - interval '1 minute' WHERE id = ?", id)
        jdbc.execute("ALTER TABLE examinations ADD CONSTRAINT import_failure_test CHECK (weight_kg <> 99)")
        try {
            worker.processNext()
            report(id, "QUEUED")
            assertCounts(0, 0, 0)
        } finally {
            jdbc.execute("ALTER TABLE examinations DROP CONSTRAINT import_failure_test")
        }
        jdbc.update("UPDATE patient_import_jobs SET available_at = now() WHERE id = ?", id)
        worker.processNext()
        report(id, "SUCCEEDED")
        assertCounts(1, 251, 252)
    }

    private fun login(email: String, canImport: Boolean): Cookie {
        val password = "SyntheticTestPassword!"
        employees.save(EmployeeEntity(
            displayName = "Test Employee", login = email, passwordHash = passwords.encode(password),
            permissions = if (canImport) mutableSetOf(EmployeePermission.IMPORT_PATIENTS) else mutableSetOf(),
        ))
        return assertNotNull(mvc.post("/api/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email","password":"$password"}"""
        }.andExpect { status { isOk() } }.andReturn().response.getCookie("access_token"))
    }

    private fun upload(bytes: ByteArray, name: String = "patients.csv", key: String? = null, encoding: String? = null) =
        mvc.multipart("/api/admin/upload") {
            file(MockMultipartFile("file", name, "application/octet-stream", bytes))
            cookie(owner)
            if (key != null) header("Idempotency-Key", key)
            if (encoding != null) param("encoding", encoding)
        }

    private fun submit(bytes: ByteArray, name: String = "patients.csv", key: String? = null, encoding: String? = null): UUID {
        val response = upload(bytes, name, key, encoding).andExpect { status { isAccepted() } }.andReturn().response
        val id = UUID.fromString(json.readTree(response.contentAsByteArray).path("jobId").asText())
        assertEquals("/api/admin/upload/jobs/$id", response.getHeader("Location"))
        return id
    }

    private fun report(id: UUID, state: String) = json.readTree(
        mvc.get("/api/admin/upload/jobs/$id") { cookie(owner) }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value(state) }
        }.andReturn().response.contentAsByteArray,
    ).path("report")

    private fun assertCounts(imports: Long, patients: Long, examinations: Long) {
        assertEquals(imports, jdbc.queryForObject("SELECT count(*) FROM patient_imports", Long::class.java))
        assertEquals(patients, jdbc.queryForObject("SELECT count(*) FROM patients", Long::class.java))
        assertEquals(examinations, jdbc.queryForObject("SELECT count(*) FROM examinations", Long::class.java))
    }

    private fun csv(vararg rows: String) = (listOf(header) + rows).joinToString("\n").toByteArray()

    @TestConfiguration(proxyBeanMethods = false)
    @Import(UploadController::class, PatientImportService::class, ImportJobRepository::class, ImportStorage::class,
        ImportTemplate::class, PatientImportWriter::class, PatientImportWorker::class)
    class ImportComponents

    companion object {
        private val directory = Files.createTempDirectory("cardio-import-test-")
        private const val header = "file_patient_key,observed_from,observed_to,age_years,gender_code,district_code,profession_code,alcohol_code,chronic_lung_disease,height_cm,weight_kg"
        private const val valid = "A-1,2026-03-01,2026-03-01,45,1,2,3,0,1,175,80"

        @JvmStatic
        @DynamicPropertySource
        fun configureImport(registry: DynamicPropertyRegistry) {
            registry.add("app.patient-import.directory", directory::toString)
        }
    }
}
