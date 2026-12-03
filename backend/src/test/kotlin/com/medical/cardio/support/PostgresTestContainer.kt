package com.medical.cardio.support

import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class PostgresTestContainer : AutoCloseable {
    val dataSource: DriverManagerDataSource
    private val stopContainer: () -> Unit

    init {
        val container = tryStartTestcontainers()
        if (container != null) {
            dataSource = DriverManagerDataSource(container.jdbcUrl, container.username, container.password)
            stopContainer = container::close
        } else {
            val name = "cardio-pg-test-${UUID.randomUUID()}"
            dataSource = startWithDockerCli(name)
            stopContainer = { docker("rm", "-f", name) }
        }
    }

    override fun close() = stopContainer()

    private fun tryStartTestcontainers(): PostgreSQLContainer<Nothing>? = try {
        PostgreSQLContainer<Nothing>(IMAGE).apply {
            withDatabaseName(DATABASE)
            withUsername(USER)
            withPassword(PASSWORD)
            start()
        }
    } catch (_: Exception) {
        null
    }

    private fun startWithDockerCli(name: String): DriverManagerDataSource {
        docker(
            "run", "-d", "--rm",
            "--name", name,
            "-e", "POSTGRES_DB=$DATABASE",
            "-e", "POSTGRES_USER=$USER",
            "-e", "POSTGRES_PASSWORD=$PASSWORD",
            "-p", "127.0.0.1::5432",
            IMAGE,
            timeoutSeconds = 120,
        )

        try {
            val port = docker("port", name, "5432/tcp").substringAfterLast(':').toInt()
            awaitReady(name)
            return DriverManagerDataSource("jdbc:postgresql://127.0.0.1:$port/$DATABASE", USER, PASSWORD)
        } catch (exception: Exception) {
            try {
                docker("rm", "-f", name)
            } catch (cleanupException: Exception) {
                exception.addSuppressed(cleanupException)
            }
            throw exception
        }
    }

    private fun awaitReady(name: String) {
        repeat(30) {
            val (exitCode, _) = runDocker(
                listOf("exec", name, "pg_isready", "-h", "127.0.0.1", "-U", USER, "-d", DATABASE),
                timeoutSeconds = 10,
            )
            if (exitCode == 0) return
            Thread.sleep(1000)
        }
        error("Test PostgreSQL did not become ready")
    }

    private fun docker(vararg arguments: String, timeoutSeconds: Long = 10): String {
        val (exitCode, output) = runDocker(arguments.toList(), timeoutSeconds)
        check(exitCode == 0) { "Docker command failed: docker ${arguments.first()}: $output" }
        return output
    }

    private fun runDocker(arguments: List<String>, timeoutSeconds: Long): Pair<Int, String> {
        val process = ProcessBuilder(listOf("docker") + arguments)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Docker command timed out: docker ${arguments.first()}")
        }
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        return process.exitValue() to output
    }

    private companion object {
        const val IMAGE = "postgres:16-alpine"
        const val DATABASE = "cardio_test"
        const val USER = "test_user"
        const val PASSWORD = "test_pass"
    }
}
