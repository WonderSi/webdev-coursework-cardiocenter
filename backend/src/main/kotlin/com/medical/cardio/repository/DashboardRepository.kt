package com.medical.cardio.repository

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

data class DashboardCount(val name: String, val count: Long)
data class DashboardAgeCount(val ageGroup: String, val gender: String, val count: Long)

@Repository
class DashboardRepository(private val jdbc: JdbcTemplate) {
    fun summary(modelKind: String): Map<String, Any?> = jdbc.queryForMap("""
        SELECT count(*) AS total, avg(age_years) AS average_age
        FROM active_examinations
        $RECORD_KIND_FILTER
    """.trimIndent(), modelKind == "city")

    fun byGender(modelKind: String): List<DashboardCount> = byCode(modelKind, "gender_code", GENDERS)
    fun byAlcohol(modelKind: String): List<DashboardCount> = byCode(modelKind, "alcohol_code", ALCOHOL)
    fun byProfession(modelKind: String): List<DashboardCount> = byCode(modelKind, "profession_code", PROFESSIONS)
    fun byDistrict(modelKind: String): List<DashboardCount> = byCode(modelKind, "district_code", DISTRICTS)

    private fun byCode(modelKind: String, column: String, labels: Map<Int, String>): List<DashboardCount> =
        jdbc.query("""
            SELECT $column AS code, count(*) AS count
            FROM active_examinations
            $RECORD_KIND_FILTER
            GROUP BY code
        """.trimIndent(), { row, _ ->
            val code = row.getObject("code", Int::class.javaObjectType)
            DashboardCount(labels[code] ?: "Нет данных", row.getLong("count"))
        }, modelKind == "city").sortedWith(compareByDescending<DashboardCount> { it.count }.thenBy { it.name })

    fun byAgeAndGender(modelKind: String): List<DashboardAgeCount> = jdbc.query("""
        SELECT CASE WHEN age_years < 30 THEN '<30' WHEN age_years < 40 THEN '30–39'
                    WHEN age_years < 50 THEN '40–49' WHEN age_years < 60 THEN '50–59'
                    WHEN age_years < 70 THEN '60–69' ELSE '70+' END AS age_group,
               gender_code, count(*) AS count
        FROM active_examinations
        $RECORD_KIND_FILTER AND age_years IS NOT NULL AND gender_code IS NOT NULL
        GROUP BY age_group, gender_code
    """.trimIndent(), { row, _ ->
        DashboardAgeCount(row.getString("age_group"), GENDERS.getValue(row.getInt("gender_code")), row.getLong("count"))
    }, modelKind == "city")

    fun byBmi(modelKind: String): List<DashboardCount> = counts("""
        SELECT CASE WHEN height_cm IS NULL OR weight_kg IS NULL THEN 'Нет данных'
                    WHEN weight_kg / power(height_cm / 100.0, 2) < 18.5 THEN 'Недостаточный'
                    WHEN weight_kg / power(height_cm / 100.0, 2) < 25 THEN 'Нормальный'
                    WHEN weight_kg / power(height_cm / 100.0, 2) < 30 THEN 'Избыточный'
                    ELSE 'Ожирение' END AS name, count(*) AS count
        FROM active_examinations
        $RECORD_KIND_FILTER
        GROUP BY name
    """.trimIndent(), modelKind)

    fun byLungDisease(modelKind: String): List<DashboardCount> = counts("""
        SELECT CASE chronic_lung_disease WHEN TRUE THEN 'Да' WHEN FALSE THEN 'Нет' ELSE 'Нет данных' END AS name,
               count(*) AS count
        FROM active_examinations
        $RECORD_KIND_FILTER
        GROUP BY name
    """.trimIndent(), modelKind)

    fun labCoverage(modelKind: String): Map<String, Any?> = jdbc.queryForMap("""
        SELECT count(glucose_mmol_l) AS glucose, count(cholesterol_mmol_l) AS cholesterol,
               count(hdl_mmol_l) AS hdl_cholesterol, count(ldl_mmol_l) AS ldl_cholesterol,
               count(triglycerides_mmol_l) AS triglycerides
        FROM active_examinations
        $RECORD_KIND_FILTER
    """.trimIndent(), modelKind == "city")

    private fun counts(sql: String, modelKind: String): List<DashboardCount> =
        jdbc.query(sql, { row, _ -> DashboardCount(row.getString("name"), row.getLong("count")) }, modelKind == "city")

    private companion object {
        // V1 enforces observed_from <= observed_to, so a different end date denotes a period summary.
        const val RECORD_KIND_FILTER = "WHERE (observed_from = observed_to) = ?"

        val GENDERS = mapOf(1 to "Мужской", 2 to "Женский")
        val ALCOHOL = mapOf(0 to "Никогда не употреблял", 1 to "Употреблял ранее", 2 to "Употребляю")
        val DISTRICTS = mapOf(
            1 to "Рудничный", 2 to "Центральный", 3 to "Заводской", 4 to "Кировский",
            5 to "Ленинский", 6 to "Сельская местность",
        )
        // The profession codes follow the notebook-13-v1 classification used by the survey.
        val PROFESSIONS = mapOf(
            1 to "Руководители и представители власти",
            2 to "Специалисты высшего уровня квалификации",
            3 to "Специалисты среднего уровня квалификации",
            4 to "Служащие по подготовке и оформлению документации",
            5 to "Работники сферы услуг, охраны и продавцы",
            6 to "Квалифицированные работники сельского/лесного хозяйства, рыбоводства",
            7 to "Рабочие промышленных предприятий, строительства и транспорта",
            8 to "Операторы установок и машин, сборщики",
            9 to "Неквалифицированные рабочие",
            10 to "Военнослужащие",
            11 to "Пенсионер",
            12 to "Ведение домашнего хозяйства",
            13 to "Другое",
        )
    }
}
