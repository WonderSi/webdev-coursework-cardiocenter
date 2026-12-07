package com.medical.cardio.service

import com.medical.cardio.dto.ExaminationEditRequest
import com.medical.cardio.dto.ExaminationHistoryItem
import com.medical.cardio.dto.ManualExaminationRequest
import com.medical.cardio.dto.PatientCardFilters
import com.medical.cardio.dto.PatientCardListItem
import com.medical.cardio.dto.PatientCardsPage
import com.medical.cardio.repository.ExaminationRepository
import com.medical.cardio.repository.PatientArchiveRepository
import com.medical.cardio.repository.PatientCardRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.cache.CacheManager
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal

@Service
internal class PatientService(
    private val cards: PatientCardRepository,
    private val examinations: ExaminationRepository,
    private val archives: PatientArchiveRepository,
    private val caches: ObjectProvider<CacheManager>,
) {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun listCards(page: Int, size: Int, sort: String, filters: PatientCardFilters): PatientCardsPage {
        validatePage(page, size)
        if (filters.importId != null && filters.importId <= 0) {
            invalidExaminationField("importId", "Укажите положительный ID импорта.")
        }
        if (filters.districtCode != null && filters.districtCode !in 1..6) {
            invalidExaminationField("districtCode", "Укажите код района от 1 до 6.")
        }
        if (filters.observedFrom != null && filters.observedTo != null && filters.observedTo < filters.observedFrom) {
            invalidExaminationField("observedTo", "Конец периода раньше начала.")
        }
        val direction = Sort.Direction.fromOptionalString(sort).orElse(null)
            ?: invalidExaminationField("sort", "Укажите порядок asc или desc.")
        return cards.findPage(page, size, direction, filters.copy(patientCode = filters.patientCode?.let { normalizeCardCode(it) }))
    }

    fun createCard(login: String): String =
        cards.insertManual(login) ?: throw NoSuchElementException("Employee not found")

    fun getCard(patientCode: String): PatientCardListItem =
        cards.findByCode(normalizeCardCode(patientCode)) ?: throw NoSuchElementException("Patient card not found")

    fun history(patientCode: String, page: Int, size: Int): List<ExaminationHistoryItem> {
        val code = normalizeCardCode(patientCode)
        validatePage(page, size)
        return examinations.findHistory(code, size, page.toLong() * size)
            ?: throw NoSuchElementException("Patient card not found")
    }

    fun getExamination(patientCode: String, examinationId: Long): ExaminationHistoryItem =
        examinations.findByCardAndId(normalizeCardCode(patientCode), examinationId)
            ?: throw NoSuchElementException("Examination not found")

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun archiveCard(patientCode: String, editor: String) {
        val code = normalizeCardCode(patientCode)
        val target = archives.lockCard(code) ?: throw NoSuchElementException("Patient card not found")
        if (target.archived) return
        archives.archiveCard(target.id, editor)
        clearDashboardAfterCommit()
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun archiveExamination(patientCode: String, examinationId: Long, editor: String) {
        val code = normalizeCardCode(patientCode)
        val patientId = cards.lockActiveId(code) ?: throw NoSuchElementException("Patient card not found")
        val archived = archives.lockExamination(patientId, examinationId) ?: throw NoSuchElementException("Examination not found")
        if (archived) return
        archives.archiveExamination(examinationId, editor)
        clearDashboardAfterCommit()
    }

    @Transactional(rollbackFor = [Exception::class])
    fun editExamination(
        patientCode: String,
        examinationId: Long,
        request: ExaminationEditRequest,
        editor: String,
    ): ExaminationHistoryItem {
        val code = normalizeCardCode(patientCode)
        val revision = ExaminationEdit.revision(request.revision)
        val changes = ExaminationEdit.parse(request.changes)
        val patientId = cards.lockActiveId(code) ?: throw NoSuchElementException("Patient card not found")
        val current = examinations.findForUpdate(patientId, examinationId) ?: throw NoSuchElementException("Examination not found")
        if (current.revision != revision) throw ExaminationRevisionConflictException()

        ExaminationEdit.validateUnits(changes, current)
        val updated = examinations.updateIfChanged(examinationId, changes) ?: return current
        examinations.recordChange(patientId, current, updated, editor)
        clearDashboardAfterCommit()
        return updated
    }

    @Transactional
    fun append(patientCode: String, request: ManualExaminationRequest, login: String) {
        val code = normalizeCardCode(patientCode)
        if (request.patientCode != null) {
            invalidExaminationField("patientCode", "Код карточки передаётся в адресе запроса.")
        }
        val date = request.examinationDate
        if (date != null && (request.periodStart != null || request.periodEnd != null)) {
            invalidExaminationField("examinationDate", "Укажите одну дату обследования или обе границы периода.")
        }
        val start = date ?: request.periodStart
            ?: invalidExaminationField("periodStart", "Укажите дату обследования или начало периода.")
        val end = date ?: request.periodEnd
            ?: invalidExaminationField("periodEnd", "Укажите конец периода.")

        val alcohol = request.alcohol
        if (alcohol == null || alcohol !in BigDecimal.ONE..BigDecimal.valueOf(3) || alcohol.stripTrailingZeros().scale() > 0) {
            invalidExaminationField("alcohol", "Укажите целое число от 1 до 3.")
        }

        val input = mapOf(
            "observed_from" to ((if (date == null) "periodStart" else "examinationDate") to start),
            "observed_to" to ((if (date == null) "periodEnd" else "examinationDate") to end),
            "age_years" to ("age" to request.age),
            "gender_code" to ("gender" to request.gender),
            "district_code" to ("region" to request.region),
            "profession_code" to ("profession" to request.profession),
            "alcohol_code" to ("alcohol" to alcohol.subtract(BigDecimal.ONE)),
            "chronic_lung_disease" to ("chronicLungDisease" to request.chronicLungDisease),
            "height_cm" to ("height" to request.height),
            "weight_kg" to ("weight" to request.weight),
            "hip_circumference_cm" to ("hipMeasurement" to request.hipMeasurement),
            "glucose_mmol_l" to ("glucose" to request.glucose),
            "cholesterol_mmol_l" to ("cholesterol" to request.cholesterol),
            "hdl_mmol_l" to ("hdlCholesterol" to request.hdlCholesterol),
            "ldl_mmol_l" to ("ldlCholesterol" to request.ldlCholesterol),
            "triglycerides_mmol_l" to ("triglycerides" to request.triglycerides),
        )
        val values = try {
            ExaminationFields.parse(input.mapValues { (_, entry) -> entry.second?.toString().orEmpty() })
        } catch (exception: ExaminationFieldException) {
            invalidExaminationField(input.getValue(exception.field).first, exception.message.orEmpty())
        }

        val patientId = cards.lockActiveId(code) ?: throw NoSuchElementException("Patient card not found")
        if (!examinations.insertManual(patientId, login, values)) {
            throw NoSuchElementException("Employee not found")
        }
        clearDashboardAfterCommit()
    }

    private fun clearDashboardAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() = clearDashboardCache()
        })
    }

    private fun clearDashboardCache() {
        runCatching { caches.ifAvailable?.getCache("dashboard-stats")?.clear() }
            .onFailure { log.warn("Could not clear dashboard cache after saving an examination") }
    }

    private fun validatePage(page: Int, size: Int) {
        if (page < 0) invalidExaminationField("page", "Номер страницы должен быть не меньше нуля.")
        if (size !in 1..100) invalidExaminationField("size", "Размер страницы должен быть от 1 до 100.")
    }

    private fun normalizeCardCode(raw: String): String {
        val code = raw.trim()
        if (code.length !in 1..100 || code.any { it.isISOControl() }) {
            invalidExaminationField("patientCode", "Укажите код карточки длиной от 1 до 100 символов.")
        }
        return code
    }

    private companion object {
        val log = LoggerFactory.getLogger(PatientService::class.java)
    }
}
