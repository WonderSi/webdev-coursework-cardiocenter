package com.medical.cardio.service.upload

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID

@Component
internal class ImportStorage(@Value("\${app.patient-import.directory:\${user.home}/.cardiocenter/patient-imports}") directory: String) {
    private val root = Path.of(directory).toAbsolutePath().normalize()

    fun store(id: UUID, file: MultipartFile): String {
        Files.createDirectories(root)
        val part = Files.createTempFile(root, "import-$id-", ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            DigestInputStream(file.inputStream, digest).use { input ->
                Files.newOutputStream(part).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var size = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        size += read
                        if (size > ImportLimits.FILE_BYTES) throw ImportFileException("IMPORT_TOO_LARGE", "Размер файла превышает 10 МБ.")
                        output.write(buffer, 0, read)
                    }
                    if (size == 0L) invalidFile("Файл пуст.")
                }
            }
            Files.move(part, source(id), StandardCopyOption.ATOMIC_MOVE)
            return HexFormat.of().formatHex(digest.digest())
        } finally {
            Files.deleteIfExists(part)
        }
    }

    fun source(id: UUID): Path = root.resolve("import-$id.upload")

    fun createNormalizedFile(id: UUID): Path = Files.createTempFile(root, "import-$id-", ".rows")

    fun delete(id: UUID) {
        Files.deleteIfExists(source(id))
    }

    fun cleanup(isActive: (UUID) -> Boolean) {
        if (!Files.isDirectory(root)) return
        val cutoff = Instant.now().minus(1, ChronoUnit.HOURS)
        Files.newDirectoryStream(root, "import-*").use { files ->
            for (file in files) {
                val match = OWNED_FILE.matchEntire(file.fileName.toString()) ?: continue
                if (!Files.getLastModifiedTime(file).toInstant().isBefore(cutoff)) continue
                val id = UUID.fromString(match.groupValues[1])
                if (match.groupValues[2] == "upload" && isActive(id)) continue
                Files.deleteIfExists(file)
            }
        }
    }

    private companion object {
        val OWNED_FILE = Regex("import-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(?:-[0-9]+)?\\.(upload|part|rows)")
    }
}
