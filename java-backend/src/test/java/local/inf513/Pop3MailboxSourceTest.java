package local.inf513;

import local.inf513.email.inbound.MailboxSource;
import local.inf513.email.inbound.Pop3MailboxSource;
import local.inf513.email.inbound.ProcessedMailboxUids;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Pop3MailboxSourceTest {
    @TempDir Path temp;

    @Test
    void retrievesByUidInReadOnlyModeWithoutDeletingMailboxMessages() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            List<String> commands = java.util.Collections.synchronizedList(new ArrayList<>());
            String raw = """
                    From: reader@example.invalid
                    To: repository@p1.invalid
                    Message-ID: <pop3-fake@example.invalid>
                    Subject: AYUDA[]
                    X-P1-Timestamp: 1770000000
                    X-P1-Nonce: 0123456789abcdef0123456789abcdef
                    X-P1-Signature: 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
                    Content-Type: text/plain; charset=UTF-8

                    """.replace("\n", "\r\n");
            CompletableFuture<Void> server = CompletableFuture.runAsync(() -> {
                try (Socket socket = listener.accept();
                     BufferedReader input = new BufferedReader(new InputStreamReader(
                             socket.getInputStream(), StandardCharsets.US_ASCII));
                     PrintWriter output = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII)) {
                    output.print("+OK local test mailbox\r\n");
                    output.flush();
                    String command;
                    while ((command = input.readLine()) != null) {
                        commands.add(command);
                        String upper = command.toUpperCase(java.util.Locale.ROOT);
                        if (upper.equals("CAPA")) {
                            output.print("+OK capabilities\r\nUSER\r\nUIDL\r\nTOP\r\n.\r\n");
                        } else if (upper.startsWith("USER ") || upper.startsWith("PASS ")) {
                            output.print("+OK accepted\r\n");
                        } else if (upper.equals("STAT")) {
                            output.print("+OK 1 " + raw.getBytes(StandardCharsets.US_ASCII).length + "\r\n");
                        } else if (upper.equals("UIDL")) {
                            output.print("+OK unique IDs\r\n1 test-uid-001\r\n.\r\n");
                        } else if (upper.startsWith("UIDL ")) {
                            output.print("+OK 1 test-uid-001\r\n");
                        } else if (upper.equals("LIST")) {
                            output.print("+OK sizes\r\n1 " + raw.getBytes(StandardCharsets.US_ASCII).length + "\r\n.\r\n");
                        } else if (upper.startsWith("LIST ")) {
                            output.print("+OK 1 " + raw.getBytes(StandardCharsets.US_ASCII).length + "\r\n");
                        } else if (upper.startsWith("TOP ")) {
                            output.print("+OK headers\r\n");
                            for (String line : raw.split("\r\n", -1)) {
                                if (line.isEmpty()) break;
                                output.print(line + "\r\n");
                            }
                            output.print("\r\n.\r\n");
                        } else if (upper.startsWith("RETR ")) {
                            output.print("+OK message\r\n");
                            for (String line : raw.split("\r\n", -1)) {
                                output.print((line.startsWith(".") ? "." : "") + line + "\r\n");
                            }
                            output.print(".\r\n");
                        } else if (upper.equals("QUIT")) {
                            output.print("+OK bye\r\n");
                            break;
                        } else if (upper.equals("NOOP")) {
                            output.print("+OK\r\n");
                        } else {
                            output.print("-ERR unsupported command\r\n");
                        }
                        output.flush();
                    }
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            });

            String queueKey = java.util.Base64.getEncoder().encodeToString(new byte[32]);
            ProcessedMailboxUids checkpoint = new ProcessedMailboxUids(temp.resolve("uid-checkpoints"), queueKey);
            List<MailboxSource.MailboxMessage> received = new ArrayList<>();
            Pop3MailboxSource source = new Pop3MailboxSource("127.0.0.1", listener.getLocalPort(),
                    "fixture-user", "fixture-password", false, false, 2_000);
            source.poll(checkpoint, 10, received::add);
            server.get(5, TimeUnit.SECONDS);

            assertEquals(1, received.size());
            assertEquals("test-uid-001", received.get(0).uid());
            assertTrue(new String(received.get(0).rawMessage(), StandardCharsets.UTF_8).contains("X-P1-Signature:"));
            assertFalse(commands.stream().anyMatch(command -> command.toUpperCase().startsWith("DELE")));
        }
    }
}
