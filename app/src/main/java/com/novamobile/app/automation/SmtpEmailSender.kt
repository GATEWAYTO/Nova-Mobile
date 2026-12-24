package com.novamobile.app.automation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Lightweight pure-Kotlin SMTPS (SSL on port 465) client for Gmail App Passwords.
 * Zero JavaMail/Jakarta dependencies -> zero APK bloat, zero R8 issues, minimal RAM footprint.
 */
object SmtpEmailSender {

    fun encodeUtf8Base64(text: String): String {
        return Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun encodeMimeSubject(subject: String): String {
        val clean = subject.replace("\r", " ").replace("\n", " ").trim()
        return "=?UTF-8?B?${encodeUtf8Base64(clean)}?="
    }

    fun buildMimePayload(from: String, to: String, subject: String, body: String): String {
        val encodedBody = encodeUtf8Base64(body)
            .chunked(76)
            .joinToString("\r\n")
        return buildString {
            append("From: ").append(from).append("\r\n")
            append("To: ").append(to).append("\r\n")
            append("Subject: ").append(encodeMimeSubject(subject)).append("\r\n")
            append("MIME-Version: 1.0\r\n")
            append("Content-Type: text/plain; charset=UTF-8\r\n")
            append("Content-Transfer-Encoding: base64\r\n")
            append("\r\n")
            append(encodedBody).append("\r\n")
            append(".\r\n")
        }
    }

    suspend fun sendGmail(
        fromEmail: String,
        appPassword: String,
        toEmail: String,
        subject: String,
        body: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanFrom = fromEmail.trim()
        val cleanPass = appPassword.replace(" ", "").trim()
        val cleanTo = toEmail.trim()

        if (cleanFrom.isBlank() || cleanPass.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Gmail address or App Password not configured in Settings."))
        }
        if (cleanTo.isBlank() || !cleanTo.contains("@")) {
            return@withContext Result.failure(IllegalStateException("Invalid recipient email address: $cleanTo"))
        }

        var socket: SSLSocket? = null
        try {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            socket = (factory.createSocket("smtp.gmail.com", 465) as SSLSocket).apply {
                soTimeout = 15_000
                startHandshake()
            }
            val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, StandardCharsets.UTF_8))

            fun readResponse(): Pair<Int, String> {
                val lines = StringBuilder()
                var code = -1
                while (true) {
                    val line = reader.readLine() ?: break
                    lines.append(line).append("\n")
                    if (line.length >= 3) {
                        code = line.substring(0, 3).toIntOrNull() ?: code
                        if (line.length == 3 || line[3] == ' ') break
                    } else {
                        break
                    }
                }
                return code to lines.toString().trim()
            }

            fun sendCmd(cmd: String, expectedPrefix: Int): String {
                writer.write(cmd)
                writer.write("\r\n")
                writer.flush()
                val (code, resp) = readResponse()
                if (code / 100 != expectedPrefix) {
                    throw IllegalStateException("SMTP $code: $resp")
                }
                return resp
            }

            val (greetCode, greetResp) = readResponse()
            if (greetCode != 220) throw IllegalStateException("SMTP greeting failed ($greetCode): $greetResp")

            sendCmd("EHLO novamobile.local", 2)
            sendCmd("AUTH LOGIN", 3)
            sendCmd(encodeUtf8Base64(cleanFrom), 3)
            sendCmd(encodeUtf8Base64(cleanPass), 2)
            sendCmd("MAIL FROM:<$cleanFrom>", 2)
            sendCmd("RCPT TO:<$cleanTo>", 2)
            sendCmd("DATA", 3)

            writer.write(buildMimePayload(cleanFrom, cleanTo, subject, body))
            writer.flush()
            val (dataCode, dataResp) = readResponse()
            if (dataCode / 100 != 2) {
                throw IllegalStateException("Email send failed ($dataCode): $dataResp")
            }

            try { sendCmd("QUIT", 2) } catch (_: Exception) {}
            Result.success("Email sent automatically to $cleanTo (Subject: $subject).")
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Gmail SMTP error: ${e.message}"))
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }
}
