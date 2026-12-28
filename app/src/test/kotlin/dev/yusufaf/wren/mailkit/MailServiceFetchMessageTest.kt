package dev.yusufaf.wren.mailkit

import com.fsck.k9.mail.internet.BinaryTempFileBody
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Runs the real IMAP stack against a scripted server, because the bug lives in how it parses a FETCH response. */
class MailServiceFetchMessageTest {

    @Before
    fun setUp() {
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")!!))
    }

    @Test
    fun `body survives when the server sends the headers first`() = assertBodyIsRead(bodyFirst = false)

    @Test
    fun `body survives when the server sends the body first`() = assertBodyIsRead(bodyFirst = true)

    @Test
    fun `a message the server no longer has is an error and is not marked read`() {
        ScriptedImapServer(bodyFirst = false, hasMessage = false).use { server ->
            val account = TEST_ACCOUNT.copy(host = "127.0.0.1", port = server.port)

            assertThrows(MessageNotFoundException::class.java) {
                runBlocking { MailService(FakeSocketFactory).fetchMessage(account, "1") }
            }
            assertTrue(server.commands.any { it.startsWith("UID FETCH") })
            assertFalse(server.commands.any { it.startsWith("UID STORE") })
        }
    }

    private fun assertBodyIsRead(bodyFirst: Boolean) {
        ScriptedImapServer(bodyFirst).use { server ->
            val account = TEST_ACCOUNT.copy(host = "127.0.0.1", port = server.port)
            val detail = runBlocking { MailService(FakeSocketFactory).fetchMessage(account, "1") }

            assertEquals("Hello from the body", detail.body)
            assertEquals("Greetings", detail.subject)
            assertEquals("Ann", detail.sender)
        }
    }
}

private class ScriptedImapServer(
    private val bodyFirst: Boolean,
    private val hasMessage: Boolean = true,
) : AutoCloseable {
    val commands = CopyOnWriteArrayList<String>()
    private val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = serverSocket.localPort

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val socket = serverSocket.accept()
                    thread(isDaemon = true) { runCatching { socket.use(::serve) } }
                }
            }
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val output = socket.getOutputStream()
        fun send(text: String) {
            output.write(text.toByteArray(Charsets.ISO_8859_1))
            output.flush()
        }

        send("* OK ready\r\n")
        while (true) {
            val line = input.readLine() ?: return
            val tag = line.substringBefore(' ')
            val command = line.substringAfter(' ').uppercase()
            commands += command
            when {
                command.startsWith("CAPABILITY") -> send("* CAPABILITY IMAP4REV1 AUTH=PLAIN\r\n")
                command.startsWith("AUTHENTICATE") -> {
                    send("+ \r\n")
                    input.readLine()
                }
                command.startsWith("LIST") -> send("* LIST () \"/\" INBOX\r\n")
                command.startsWith("SELECT") -> send("* 1 EXISTS\r\n* OK [UIDVALIDITY 1] ok\r\n")
                command.startsWith("UID FETCH") && hasMessage -> send(fetchResponse(command))
            }
            send("$tag OK done\r\n")
        }
    }

    private fun fetchResponse(command: String): String {
        val parts = buildList {
            if ("HEADER.FIELDS" in command) add("BODY[HEADER.FIELDS (SUBJECT FROM)] {${HEADERS.length}}\r\n$HEADERS")
            if ("BODY.PEEK[]" in command) add("BODY[]<0> {${MESSAGE.length}}\r\n$MESSAGE")
        }
        val ordered = if (bodyFirst) parts.reversed() else parts
        return "* 1 FETCH (UID 1 FLAGS () ${ordered.joinToString(" ")})\r\n"
    }

    override fun close() = serverSocket.close()

    private companion object {
        const val HEADERS = "Subject: Greetings\r\nFrom: Ann <ann@example.test>\r\nContent-Type: text/plain\r\n\r\n"
        const val MESSAGE = HEADERS + "Hello from the body\r\n"
    }
}
