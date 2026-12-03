package com.medical.cardio

import com.medical.cardio.service.LoginAttemptCounterResult
import com.medical.cardio.service.RedisLoginAttemptCounter
import com.medical.cardio.support.PostgresTestContainer
import org.junit.jupiter.api.BeforeEach
import org.mockito.BDDMockito.given
import org.mockito.kotlin.any
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean

@SpringBootTest
@ActiveProfiles("test")
abstract class BaseIntegrationTest {

    @MockitoBean
    private lateinit var loginAttemptCounter: RedisLoginAttemptCounter

    @BeforeEach
    protected fun allowLoginAttempts() {
        given(loginAttemptCounter.increment(any(), any()))
            .willReturn(LoginAttemptCounterResult(attempts = 1L, remainingTtlMs = 60000L))
    }

    companion object {
        private val postgres by lazy {
            PostgresTestContainer().also { container ->
                Runtime.getRuntime().addShutdownHook(Thread { container.close() })
            }
        }

        @DynamicPropertySource
        @JvmStatic
        fun overrideProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { postgres.dataSource.url }
            registry.add("spring.datasource.username") { postgres.dataSource.username }
            registry.add("spring.datasource.password") { postgres.dataSource.password }
        }
    }
}
