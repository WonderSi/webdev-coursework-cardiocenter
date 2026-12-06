package com.medical.cardio.controller

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.BaseIntegrationTest
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.repository.ExaminationRepository
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.repository.PatientCardRepository
import com.medical.cardio.service.ExaminationFields
import com.medical.cardio.service.PatientService
import com.medical.cardio.service.upload.ImportJobRepository
import com.medical.cardio.service.upload.ImportLimits
import com.medical.cardio.service.upload.ImportObservation
import com.medical.cardio.service.upload.ImportStorage
import com.medical.cardio.service.upload.ImportTemplate
import com.medical.cardio.service.upload.PatientImportService
import com.medical.cardio.service.upload.PatientImportWorker
import com.medical.cardio.service.upload.PatientImportWriter
import jakarta.servlet.http.Cookie
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.annotation.Import
import org.springframework.core.NestedExceptionUtils
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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
    @Autowired private lateinit var writer: PatientImportWriter
    @Autowired private lateinit var jobs: ImportJobRepository
    @MockitoBean private lateinit var cacheManager: CacheManager
    private lateinit var owner: Cookie
    private lateinit var other: Cookie
    private lateinit var reader: Cookie

    @BeforeEach
    fun setUp() {
        owner = login("import-owner@example.invalid", EmployeePermission.IMPORT_PATIENTS)
        other = login("import-other@example.invalid", EmployeePermission.IMPORT_PATIENTS, EmployeePermission.EDIT_PATIENTS)
        reader = login("import-reader@example.invalid", EmployeePermission.VIEW_PATIENTS)
    }

    @AfterEach
    fun cleanUp() {
        jdbc.update("""
            DELETE FROM examinations USING patients, employees
            WHERE examinations.patient_id = patients.id AND patients.created_by = employees.id
              AND employees.login LIKE 'import-%@example.invalid'
        """.trimIndent())
        jdbc.update("""
            DELETE FROM patients USING employees
            WHERE patients.created_by = employees.id AND employees.login LIKE 'import-%@example.invalid'
        """.trimIndent())
        jdbc.update("DELETE FROM patient_import_jobs")
        jdbc.update("DELETE FROM patient_imports")
        jdbc.update("DELETE FROM employee_sessions WHERE employee_id IN (SELECT id FROM employees WHERE login LIKE 'import-%@example.invalid')")
        jdbc.update("DELETE FROM employee_permissions WHERE employee_id IN (SELECT id FROM employees WHERE login LIKE 'import-%@example.invalid')")
        jdbc.update("DELETE FROM employees WHERE login LIKE 'import-%@example.invalid'")
        Files.newDirectoryStream(directory, "import-*").use { files -> files.forEach { Files.deleteIfExists(it) } }
    }

    @Test
    fun `employee can create an empty patient card and append examinations to it`() {
        mvc.post("/api/admin/patients/cards").andExpect { status { isUnauthorized() } }
        mvc.post("/api/admin/patients/cards") { cookie(owner) }.andExpect { status { isForbidden() } }
        assertCounts(0, 0, 0)

        val importedCode = importCard()
        val editor = login("import-editor@example.invalid", EmployeePermission.EDIT_PATIENTS)
        val createdCode = createCard(editor)
        assertNotEquals(importedCode, createdCode)
        assertCounts(1, 2, 1)

        val card = jdbc.queryForMap("""
            SELECT patient.id, patient.import_id, patient.file_patient_key, employee.login
            FROM patients patient JOIN employees employee ON employee.id = patient.created_by
            WHERE patient.patient_code = ?
        """.trimIndent(), createdCode)
        assertEquals("P-${card["id"]}", createdCode)
        assertEquals("import-editor@example.invalid", card["login"])
        assertEquals(null, card["import_id"])
        assertEquals(null, card["file_patient_key"])

        for (date in listOf("2026-04-04", "2026-05-01")) {
            manualExamination(createdCode, mapOf("examinationDate" to date), editor)
                .andExpect { status { isOk() } }
        }
        assertEquals(2L, jdbc.queryForObject(
            "SELECT count(*) FROM examinations WHERE patient_id = ? AND import_id IS NULL",
            Long::class.java, card["id"],
        ))
        assertCounts(1, 2, 3)
    }

    @Test
    fun `import report identifies the cards of one file and a reader can open their history`() {
        val firstJob = submit(csv(valid, valid.replace("A-1", "A-2").replace("175,80", "175,82")))
        val secondJob = submit(csv(valid.replace("175,80", "175,95")))
        repeat(2) { worker.processNext() }
        val firstImportId = finishedImportId(firstJob)
        val secondImportId = finishedImportId(secondJob)
        assertNotEquals(firstImportId, secondImportId)
        val manualCode = createCard(other)

        patientCards(reader).andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.total") { value(4) }
            jsonPath("$.page") { value(0) }
            jsonPath("$.size") { value(50) }
            jsonPath("$.items[0].patientCode") { value(manualCode) }
            jsonPath("$.items[0].importId") { value(nullValue()) }
            jsonPath("$.items[1].importId") { value(secondImportId) }
        }

        val filter = mapOf("importId" to firstImportId.toString(), "size" to "1")
        val firstPage = patientCards(reader, filter).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(2) }
            jsonPath("$.items.length()") { value(1) }
            jsonPath("$.items[0].importId") { value(firstImportId) }
            jsonPath("$.items[0].createdAt") { isString() }
        }.andReturn().response
        val code = json.readTree(firstPage.contentAsByteArray).at("/items/0/patientCode").asText()
        history(code, reader).andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].weight") { value(82) }
        }

        val secondPage = patientCards(reader, filter + ("page" to "1")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(2) }
            jsonPath("$.items.length()") { value(1) }
        }.andReturn().response
        val olderCode = json.readTree(secondPage.contentAsByteArray).at("/items/0/patientCode").asText()
        assertNotEquals(code, olderCode)
        val ascending = filter + ("sort" to "asc")
        patientCards(reader, ascending).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(2) }
            jsonPath("$.items[0].patientCode") { value(olderCode) }
        }
        patientCards(reader, ascending + ("page" to "1")).andExpect {
            status { isOk() }
            jsonPath("$.items[0].patientCode") { value(code) }
        }
        patientCards(reader, filter + ("page" to "2")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(2) }
            jsonPath("$.items") { isEmpty() }
        }
        patientCards(reader, mapOf("importId" to Long.MAX_VALUE.toString())).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(0) }
            jsonPath("$.items") { isEmpty() }
        }
        patientCards(reader, mapOf("patientCode" to " $code ")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(1) }
            jsonPath("$.items[0].patientCode") { value(code) }
        }
        patientCards(reader, mapOf("patientCode" to "P-missing")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(0) }
            jsonPath("$.items") { isEmpty() }
        }
        patientCards(reader, mapOf("patientCode" to code, "importId" to secondImportId.toString())).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(0) }
            jsonPath("$.items") { isEmpty() }
        }
    }

    @Test
    fun `card origin is determined by creation even after a manual visit is added`() {
        val imported = importCard()
        val manual = createCard(other)
        manualExamination(imported, mapOf("examinationDate" to "2026-05-01"), other)
            .andExpect { status { isOk() } }

        patientCards(reader, mapOf("imported" to "false")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(1) }
            jsonPath("$.items[0].patientCode") { value(manual) }
        }
        patientCards(reader, mapOf("imported" to "true", "observedFrom" to "2026-05-01")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(1) }
            jsonPath("$.items[0].patientCode") { value(imported) }
        }
    }

    @Test
    fun `period and district match the same examination and each matching card is counted once`() {
        val first = createCard(other)
        val last = createCard(other)
        val mixed = createCard(other)
        createCard(other)
        for (start in listOf("2026-03-01", "2026-03-02")) {
            manualExamination(first, mapOf("periodStart" to start, "periodEnd" to "2026-03-10"), other)
                .andExpect { status { isOk() } }
        }
        manualExamination(last, mapOf("examinationDate" to "2026-03-20"), other)
            .andExpect { status { isOk() } }
        manualExamination(mixed, mapOf("examinationDate" to "2026-03-15", "region" to 3), other)
            .andExpect { status { isOk() } }
        manualExamination(mixed, mapOf("examinationDate" to "2026-03-09"), other)
            .andExpect { status { isOk() } }

        val period = mapOf("observedFrom" to "2026-03-10", "observedTo" to "2026-03-20")
        patientCards(reader, period).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(3) }
        }
        patientCards(reader, mapOf("observedTo" to "2026-03-01")).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(1) }
            jsonPath("$.items[0].patientCode") { value(first) }
        }
        val query = period + mapOf("districtCode" to "2", "sort" to "asc", "size" to "1")
        for ((page, code) in listOf(first, last).withIndex()) {
            patientCards(reader, query + ("page" to page.toString())).andExpect {
                status { isOk() }
                jsonPath("$.total") { value(2) }
                jsonPath("$.items.length()") { value(1) }
                jsonPath("$.items[0].patientCode") { value(code) }
            }
        }
        patientCards(reader, query + ("patientCode" to mixed)).andExpect {
            status { isOk() }
            jsonPath("$.total") { value(0) }
            jsonPath("$.items") { isEmpty() }
        }
    }

    @Test
    fun `listing cards requires view permission and validates the filter and paging parameters`() {
        patientCards(null).andExpect { status { isUnauthorized() } }
        patientCards(other).andExpect { status { isForbidden() } }
        val invalidFilters = mapOf(
            "page" to "-1", "size" to "101", "importId" to "0", "patientCode" to " ", "sort" to "oldest",
            "observedFrom" to "10.03.2026", "observedTo" to "2026-02-30", "districtCode" to "7",
        )
        for ((field, invalidValue) in invalidFilters) {
            patientCards(reader, mapOf(field to invalidValue)).andExpect {
                status { isBadRequest() }
                jsonPath("$.errors[0].field") { value(field) }
            }
        }
        patientCards(reader, mapOf("observedFrom" to "2026-04-01", "observedTo" to "2026-03-31")).andExpect {
            status { isBadRequest() }
            jsonPath("$.errors[0].field") { value("observedTo") }
        }
        patientCards(reader, mapOf("imported" to "unknown")).andExpect { status { isBadRequest() } }
    }

    @Test
    fun `history returns only this card in date and ID order with nulls preserved`() {
        val code = importCard()
        val otherCode = createCard(other)
        history(otherCode, reader).andExpect {
            status { isOk() }
            content { json("[]") }
        }

        manualExamination(otherCode, mapOf("examinationDate" to "2026-01-01"), other).andExpect { status { isOk() } }
        manualExamination(code, mapOf("examinationDate" to "2026-03-01"), other).andExpect { status { isOk() } }
        jdbc.update("""
            INSERT INTO examinations (patient_id, observed_from, observed_to, recorded_by)
            SELECT id, DATE '2026-02-01', DATE '2026-02-28', created_by
            FROM patients WHERE patient_code = ?
        """.trimIndent(), code)

        val response = history(code, reader).andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.length()") { value(3) }
        }.andReturn().response
        val items = json.readTree(response.contentAsByteArray)
        val (period, imported, manual) = items.toList()
        assertEquals("2026-02-01", period.path("periodStart").asText())
        assertEquals("2026-02-28", period.path("periodEnd").asText())
        assertTrue(period.path("examinationDate").isNull)
        assertTrue(period.path("age").isNull)
        assertTrue(period.path("alcohol").isNull)
        assertTrue(period.path("chronicLungDisease").isNull)
        assertEquals("2026-03-01", imported.path("examinationDate").asText())
        assertEquals("2026-03-01", manual.path("examinationDate").asText())
        assertTrue(manual.path("periodStart").isNull)
        assertEquals(1, imported.path("alcohol").asInt())
        assertEquals(3, manual.path("alcohol").asInt())
        assertEquals(1, imported.path("chronicLungDisease").asInt())
        assertEquals(0, manual.path("chronicLungDisease").asInt())
        assertTrue(imported.path("id").asLong() < manual.path("id").asLong())

        history(code, reader, page = "1", size = "1").andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].weight") { value(80) }
        }
        history(code, reader, page = "3", size = "1").andExpect {
            status { isOk() }
            content { json("[]") }
        }
    }

    @Test
    fun `history requires view permission and rejects invalid paging and unknown cards`() {
        val code = createCard(other)
        history(code, null).andExpect { status { isUnauthorized() } }
        history(code, other).andExpect { status { isForbidden() } }
        history("P-missing", reader).andExpect { status { isNotFound() } }
        history(code, reader, page = "-1").andExpect {
            status { isBadRequest() }
            jsonPath("$.errors[0].field") { value("page") }
        }
        history(code, reader, size = "101").andExpect {
            status { isBadRequest() }
            jsonPath("$.errors[0].field") { value("size") }
        }
    }

    @Test
    fun `manual visit is appended to the imported card and records the employee who added it`() {
        val code = importCard()

        manualExamination(code, mapOf("examinationDate" to "2026-04-04"), owner)
            .andExpect { status { isForbidden() } }
        manualExamination(code, mapOf("examinationDate" to "2026-04-04"), null)
            .andExpect { status { isUnauthorized() } }
        val dashboardCache = mock<Cache>()
        whenever(cacheManager.getCache("dashboard-stats")).thenReturn(dashboardCache)
        doThrow(IllegalStateException("Test cache failure")).whenever(dashboardCache).clear()
        manualExamination(code, mapOf("examinationDate" to "2026-04-04"), other)
            .andExpect { status { isOk() } }
        verify(dashboardCache).clear()
        assertCounts(1, 1, 2)

        val rows = jdbc.queryForList("""
            SELECT exam.patient_id, exam.observed_from, exam.observed_to, exam.import_id, exam.file_row,
                   exam.alcohol_code, exam.weight_kg, exam.chronic_lung_disease, employee.login
            FROM examinations exam JOIN employees employee ON employee.id = exam.recorded_by
            ORDER BY exam.id
        """.trimIndent())
        val (imported, manual) = rows
        assertEquals(imported["patient_id"], manual["patient_id"])
        assertNotNull(imported["import_id"])
        assertEquals(null, manual["import_id"])
        assertEquals(null, manual["file_row"])
        assertEquals("2026-04-04", manual["observed_from"].toString())
        assertEquals("2026-04-04", manual["observed_to"].toString())
        assertEquals("import-other@example.invalid", manual["login"])
        assertEquals(2, (manual["alcohol_code"] as Number).toInt())
        assertEquals(BigDecimal("76.25"), manual["weight_kg"])
        assertEquals(false, manual["chronic_lung_disease"])
    }

    @Test
    fun `manual entry accepts a period and rejects ambiguous dates or unknown cards`() {
        val code = importCard()
        val validDate = mapOf("examinationDate" to "2026-04-04")
        manualExamination("P-missing", validDate, other).andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
        val invalid = listOf(
            "patientCode" to (validDate + ("patientCode" to " ")),
            "periodStart" to emptyMap(),
            "periodEnd" to mapOf("periodStart" to "2026-04-01"),
            "periodEnd" to mapOf("periodStart" to "2026-04-01", "periodEnd" to "2026-03-30"),
            "examinationDate" to (validDate + ("periodStart" to "2026-04-01")),
            "examinationDate" to mapOf("examinationDate" to "2026-02-31"),
            "age" to (validDate + ("age" to 45.5)),
            "alcohol" to (validDate + ("alcohol" to 0)),
            "weight" to (validDate + ("weight" to 0)),
            "glucose" to (validDate + ("glucose" to -1)),
        )
        for ((field, overrides) in invalid) {
            manualExamination(code, overrides, other).andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("VALIDATION_ERROR") }
                jsonPath("$.errors[0].field") { value(field) }
            }
        }
        assertCounts(1, 1, 1)

        manualExamination(code, mapOf("periodStart" to "2026-04-01", "periodEnd" to "2026-04-30"), other)
            .andExpect { status { isOk() } }
        val manual = jdbc.queryForMap("SELECT observed_from, observed_to FROM examinations WHERE import_id IS NULL")
        assertEquals("2026-04-01", manual["observed_from"].toString())
        assertEquals("2026-04-30", manual["observed_to"].toString())
        assertCounts(1, 1, 2)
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

    @Test
    fun `corrupt staged row rolls back the import and previously written batch before retry`() {
        val id = submit(csv(valid))
        val job = assertNotNull(jobs.claim())
        assertEquals(id, job.id)
        val staged = Files.createTempFile(directory, "import-$id-", ".rows")
        val values = ExaminationFields.parse(header.split(',').zip(valid.split(',')).toMap())
        val rows = List(ImportLimits.BATCH_SIZE) { index ->
            json.writeValueAsString(ImportObservation(index + 2, "A-1", values))
        }
        Files.write(staged, rows + "{")

        val failure = assertFailsWith<Exception> { writer.write(job, staged, rows.size + 1) }
        assertIs<JsonProcessingException>(NestedExceptionUtils.getMostSpecificCause(failure))
        assertCounts(0, 0, 0)
        report(id, "RUNNING")

        jobs.retry(job)
        jdbc.update("UPDATE patient_import_jobs SET available_at = now() WHERE id = ?", id)
        worker.processNext()
        report(id, "SUCCEEDED")
        assertCounts(1, 1, 1)
    }

    private fun importCard(): String {
        val id = submit(csv(valid))
        worker.processNext()
        report(id, "SUCCEEDED")
        return checkNotNull(jdbc.queryForObject("SELECT patient_code FROM patients", String::class.java))
    }

    private fun createCard(employee: Cookie): String {
        val response = mvc.post("/api/admin/patients/cards") { cookie(employee) }
            .andExpect { status { isCreated() } }.andReturn().response
        return json.readTree(response.contentAsByteArray).path("patientCode").asText()
    }

    private fun patientCards(employee: Cookie?, query: Map<String, String> = emptyMap()) =
        mvc.get("/api/admin/patients") {
            if (employee != null) cookie(employee)
            query.forEach { (name, value) -> param(name, value) }
        }

    private fun finishedImportId(jobId: UUID): Long {
        val response = mvc.get("/api/admin/upload/jobs/$jobId") { cookie(owner) }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value("SUCCEEDED") }
        }.andReturn().response
        val body = json.readTree(response.contentAsByteArray)
        assertTrue(body.path("importId").isIntegralNumber)
        return body.path("importId").asLong()
    }

    private fun history(code: String, employee: Cookie?, page: String? = null, size: String? = null) =
        mvc.get("/api/admin/patients/{patientCode}/examinations", code) {
            if (employee != null) cookie(employee)
            if (page != null) param("page", page)
            if (size != null) param("size", size)
        }

    private fun manualExamination(code: String, overrides: Map<String, Any?>, employee: Cookie?) =
        mvc.post("/api/admin/patients") {
            if (employee != null) cookie(employee)
            contentType = MediaType.APPLICATION_JSON
            content = json.writeValueAsString(mapOf(
                "patientCode" to code, "age" to 45, "gender" to 1, "region" to 2, "profession" to 3,
                "alcohol" to 3, "chronicLungDisease" to 0, "height" to 175, "weight" to BigDecimal("76.25"),
            ) + overrides)
        }

    private fun login(email: String, vararg permissions: EmployeePermission): Cookie {
        val password = "SyntheticTestPassword!"
        employees.save(EmployeeEntity(
            displayName = "Test Employee", login = email, passwordHash = passwords.encode(password),
            permissions = permissions.toMutableSet(),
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
        ImportTemplate::class, PatientImportWriter::class, PatientImportWorker::class, PatientController::class,
        PatientService::class, PatientCardRepository::class, ExaminationRepository::class)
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
