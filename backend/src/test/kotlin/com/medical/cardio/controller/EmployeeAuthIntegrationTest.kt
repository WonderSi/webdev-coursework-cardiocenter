package com.medical.cardio.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.config.BootstrapAdminConfig
import com.medical.cardio.config.RefreshTokenConfig
import com.medical.cardio.config.SecurityConfig
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.EmployeeSessionEntity
import com.medical.cardio.exception.GlobalExceptionHandler
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.repository.EmployeeSessionRepository
import com.medical.cardio.security.AdminUserDetailsService
import com.medical.cardio.security.AuthCookieService
import com.medical.cardio.security.JwtAuthFilter
import com.medical.cardio.security.JwtService
import com.medical.cardio.security.ProblemResponseWriter
import com.medical.cardio.service.AuthService
import com.medical.cardio.service.AdminService
import com.medical.cardio.service.EmployeeSessionService
import com.medical.cardio.service.LoginRateLimitService
import com.medical.cardio.support.PostgresTestContainer
import jakarta.servlet.http.Cookie
import org.flywaydb.core.Flyway
import org.hamcrest.Matchers.containsInAnyOrder
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration
import org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration
import org.springframework.boot.orm.jpa.EntityManagerFactoryBuilder
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.FilterType
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Profile
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes
import org.springframework.security.core.userdetails.User
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

class EmployeeAuthIntegrationTest {
    @Test
    fun `logout immediately rejects both access tokens of the rotated session and preserves another session`() {
        PostgresTestContainer().use { postgres ->
            Flyway.configure().dataSource(postgres.dataSource).load().migrate()
            WebApplicationContextRunner()
                .withUserConfiguration(AuthTestConfiguration::class.java)
                .withInitializer { it.environment.addActiveProfile("employee-web-test") }
                .withBean(DataSource::class.java, { postgres.dataSource })
                .withPropertyValues(
                    "spring.flyway.enabled=false",
                    "spring.jpa.open-in-view=false",
                    "app.jwt.secret=ZHVtbXktdGVzdC1rZXktZm9yLWF1dGgtaW50ZWdyYXRpb24=",
                    "app.jwt.expiration-ms=900000",
                    "app.refresh-token.expiration-ms=86400000",
                    "app.refresh-token.remember-me-expiration-ms=2592000000",
                    "BOOTSTRAP_SUPER_ADMIN_EMAIL=admin@example.invalid",
                    "BOOTSTRAP_SUPER_ADMIN_PASSWORD=unused-test-password",
                )
                .run { context ->
                    context.startupFailure?.let { throw it }
                    val employeeRepository = context.getBean(EmployeeRepository::class.java)
                    val encoder = context.getBean(PasswordEncoder::class.java)
                    val jwtService = context.getBean(JwtService::class.java)
                    val json = context.getBean(ObjectMapper::class.java)
                    context.getBean(BootstrapAdminConfig::class.java).createInitialAdmin()
                    assertEquals("Суперадминистратор", employeeRepository.findByLogin("admin@example.invalid")?.displayName)

                    val employee = employeeRepository.save(
                        EmployeeEntity(
                            displayName = "Test Doctor",
                            login = "doctor@example.invalid",
                            passwordHash = encoder.encode("test-doctor-password"),
                            permissions = mutableSetOf(EmployeePermission.VIEW_MODELS),
                        ),
                    )
                    val mvc = MockMvcBuilders.webAppContextSetup(context.sourceApplicationContext)
                        .apply<DefaultMockMvcBuilder>(springSecurity())
                        .build()

                    val first = login(mvc)
                    val other = login(mvc)
                    val originalSession = jwtService.extractAccessSession(first.access.value)
                    assertNotEquals(originalSession.sessionId, jwtService.extractAccessSession(other.access.value).sessionId)
                    me(mvc, first.access).andExpect(status().isOk())

                    val wrongOwner = User.withUsername("admin@example.invalid").password("unused").roles("SUPER_ADMIN").build()
                    val wrongOwnerToken = jwtService.generateToken(wrongOwner, originalSession.sessionId)
                    me(mvc, Cookie("access_token", wrongOwnerToken)).andExpect(status().isUnauthorized())
                    val legacyToken = jwtService.generateToken(User.withUsername(employee.login).password("unused").roles("DOCTOR").build())
                    me(mvc, Cookie("access_token", legacyToken)).andExpect(status().isUnauthorized())

                    JdbcTemplate(postgres.dataSource).update(
                        "INSERT INTO employee_permissions (employee_id, permission) VALUES (?, 'RETRAIN_MODELS')",
                        employee.id,
                    )
                    me(mvc, first.access)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.permissions", containsInAnyOrder("VIEW_MODELS", "RETRAIN_MODELS")))

                    val refreshed = cookies(
                        postWithCsrf(mvc, json, "/api/auth/refresh", first.refresh)
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.permissions", containsInAnyOrder("VIEW_MODELS", "RETRAIN_MODELS")))
                            .andReturn(),
                    )
                    assertNotEquals(first.refresh.value, refreshed.refresh.value)
                    assertEquals(originalSession.sessionId, jwtService.extractAccessSession(refreshed.access.value).sessionId)
                    postWithCsrf(mvc, json, "/api/auth/refresh", first.refresh).andExpect(status().isUnauthorized())
                    me(mvc, refreshed.access).andExpect(status().isOk())

                    val cleared = cookies(
                        postWithCsrf(mvc, json, "/api/auth/logout", refreshed.refresh)
                            .andExpect(status().isOk())
                            .andReturn(),
                    )
                    assertEquals(0, cleared.access.maxAge)
                    assertEquals(0, cleared.refresh.maxAge)
                    me(mvc, first.access).andExpect(status().isUnauthorized())
                    me(mvc, refreshed.access).andExpect(status().isUnauthorized())
                    postWithCsrf(mvc, json, "/api/auth/refresh", refreshed.refresh).andExpect(status().isUnauthorized())
                    me(mvc, other.access).andExpect(status().isOk())
                }
        }
    }

    private fun login(mvc: MockMvc): AuthCookies = cookies(
        mvc.perform(
            post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("""{"email":"doctor@example.invalid","password":"test-doctor-password"}"""),
        )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.permissions[0]").value("VIEW_MODELS"))
            .andExpect(jsonPath("$.allowedSections").doesNotExist())
            .andReturn(),
    )

    private fun me(mvc: MockMvc, access: Cookie): ResultActions =
        mvc.perform(get("/api/auth/me").cookie(access))

    private fun postWithCsrf(mvc: MockMvc, json: ObjectMapper, path: String, refresh: Cookie): ResultActions {
        val csrf = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn().response
        val payload = json.readTree(csrf.contentAsByteArray)
        return mvc.perform(
            post(path).cookie(refresh, assertNotNull(csrf.getCookie("XSRF-TOKEN")))
                .header(payload["headerName"].asText(), payload["token"].asText()),
        )
    }

    private fun cookies(result: MvcResult): AuthCookies = AuthCookies(
        access = assertNotNull(result.response.getCookie("access_token")),
        refresh = assertNotNull(result.response.getCookie("refresh_token")),
    )

    private data class AuthCookies(val access: Cookie, val refresh: Cookie)

    @Configuration(proxyBeanMethods = false)
    @Profile("employee-web-test")
    @EnableAutoConfiguration(exclude = [
        JpaRepositoriesAutoConfiguration::class,
        RedisAutoConfiguration::class,
        RedisRepositoriesAutoConfiguration::class,
    ])
    @EnableJpaRepositories(
        basePackageClasses = [EmployeeRepository::class],
        includeFilters = [ComponentScan.Filter(
            type = FilterType.ASSIGNABLE_TYPE,
            classes = [EmployeeRepository::class, EmployeeSessionRepository::class],
        )],
    )
    @Import(
        AuthController::class, AuthService::class, EmployeeSessionService::class, RefreshTokenConfig::class,
        AuthCookieService::class, AdminUserDetailsService::class, BootstrapAdminConfig::class,
        JwtAuthFilter::class, JwtService::class, SecurityConfig::class, ProblemResponseWriter::class,
        GlobalExceptionHandler::class, AdminController::class, AdminService::class,
    )
    class AuthTestConfiguration {
        @Bean
        fun loginRateLimitService(): LoginRateLimitService = mock()

        @Bean
        fun entityManagerFactory(builder: EntityManagerFactoryBuilder, dataSource: DataSource) =
            builder.dataSource(dataSource)
                .managedTypes(PersistenceManagedTypes.of(EmployeeEntity::class.java.name, EmployeeSessionEntity::class.java.name))
                .properties(mapOf("hibernate.hbm2ddl.auto" to "validate"))
                .build()
    }
}
