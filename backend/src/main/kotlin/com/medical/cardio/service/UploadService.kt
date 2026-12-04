package com.medical.cardio.service

import com.medical.cardio.dto.PatientManualCreateRequest
import com.medical.cardio.repository.AdminUserRepository
import com.medical.cardio.repository.GlossaryRepository
import com.medical.cardio.repository.PatientRepository
import com.medical.cardio.service.upload.GlossaryResolver
import com.medical.cardio.service.upload.PatientMapper
import com.medical.cardio.service.upload.PatientImportSchema
import com.medical.cardio.service.upload.RowValidator
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UploadService(
    private val patientRepository: PatientRepository,
    private val glossaryRepository: GlossaryRepository,
    private val adminUserRepository: AdminUserRepository,
) {

    @CacheEvict(value = ["dashboard-stats"], allEntries = true)
    @Transactional
    fun savePatient(request: PatientManualCreateRequest, creatorEmail: String) {
        val creator = adminUserRepository.findByEmail(creatorEmail)
            ?: error("Пользователь не найден: $creatorEmail")
        val resolver = GlossaryResolver(glossaryRepository.findAllWithValues())

        val row = PatientImportSchema.toRow(request)
        val validation = RowValidator.validate(row, resolver)
        require(validation.valid) { validation.reason }
        patientRepository.save(PatientMapper.map(row, resolver, creator))
    }
}
