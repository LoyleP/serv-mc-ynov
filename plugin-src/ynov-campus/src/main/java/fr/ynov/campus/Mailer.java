package fr.ynov.campus;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Small SMTP client, enough to send one plain-text message (avoids shipping a mail library with the plugin).
 * TLS is "ssl" (implicit, port 465), "starttls" (port 587) or "none" (local tests only: login is then refused).
 * The server certificate and host name are checked.
 */
final class Mailer {

    record Settings(String host, int port, String tls, String user, String password, String from, String fromName) {}

    private static final int TIMEOUT_MS = 15_000;

    private final Settings settings;

    Mailer(Settings settings) {
        this.settings = settings;
    }

    /** Blocking: call it off the main thread. */
    void send(String to, String subject, String body) throws IOException {
        if (VerificationCodes.normalize(to) == null) throw new IOException("Invalid recipient");
        if (VerificationCodes.normalize(settings.from()) == null) throw new IOException("Invalid smtp.from");
        String tls = settings.tls().toLowerCase(Locale.ROOT);
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(settings.host(), settings.port()), TIMEOUT_MS);
        socket.setSoTimeout(TIMEOUT_MS);
        if (tls.equals("ssl")) socket = wrap(socket);
        try (Socket s = socket) {
            Session session = new Session(s);
            session.expect(220);
            session.command("EHLO ynov-minecraft", 250);
            if (tls.equals("starttls")) {
                session.command("STARTTLS", 220);
                session = new Session(wrap(s));
                session.command("EHLO ynov-minecraft", 250);
            } else if (!tls.equals("ssl") && !tls.equals("none")) {
                throw new IOException("smtp.tls must be ssl, starttls or none");
            }
            if (settings.user() != null && !settings.user().isEmpty()) {
                if (tls.equals("none")) throw new IOException("Refusing to send the SMTP password without TLS");
                String plain = "\0" + settings.user() + "\0" + settings.password();
                session.command("AUTH PLAIN " + b64(plain), 235);
            }
            session.command("MAIL FROM:<" + settings.from() + ">", 250);
            session.command("RCPT TO:<" + to + ">", 250, 251);
            session.command("DATA", 354);
            session.write(message(to, subject, body) + "\r\n.\r\n");
            session.expect(250);
            session.command("QUIT", 221);
        }
    }

    private String message(String to, String subject, String body) {
        String domain = settings.from().substring(settings.from().indexOf('@') + 1);
        StringBuilder sb = new StringBuilder();
        sb.append("From: ").append(encode(settings.fromName())).append(" <").append(settings.from()).append(">\r\n");
        sb.append("To: <").append(to).append(">\r\n");
        sb.append("Subject: ").append(encode(subject)).append("\r\n");
        sb.append("Message-ID: <").append(UUID.randomUUID()).append('@').append(domain).append(">\r\n");
        sb.append("MIME-Version: 1.0\r\n");
        sb.append("Content-Type: text/plain; charset=UTF-8\r\n");
        sb.append("Content-Transfer-Encoding: base64\r\n\r\n");
        // Base64 lines never start with a dot, so no dot-stuffing is needed before the final "."
        String encoded = Base64.getMimeEncoder(76, new byte[] {'\r', '\n'})
                .encodeToString(body.getBytes(StandardCharsets.UTF_8));
        return sb.append(encoded).toString();
    }

    /** RFC 2047 encoded word: keeps accents and makes CR/LF header injection impossible. */
    private static String encode(String header) {
        return "=?UTF-8?B?" + b64(header) + "?=";
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private SSLSocket wrap(Socket plain) throws IOException {
        SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                .createSocket(plain, settings.host(), settings.port(), true);
        SSLParameters params = ssl.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS"); // check the certificate matches the host name
        ssl.setSSLParameters(params);
        ssl.setSoTimeout(TIMEOUT_MS);
        ssl.startHandshake();
        return ssl;
    }

    private static final class Session {
        private final BufferedReader in;
        private final OutputStream out;

        Session(Socket socket) throws IOException {
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = socket.getOutputStream();
        }

        void write(String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        void command(String line, int... ok) throws IOException {
            write(line + "\r\n");
            expect(ok);
        }

        void expect(int... ok) throws IOException {
            String line;
            do {
                line = in.readLine();
                if (line == null || line.length() < 3) throw new IOException("SMTP connection closed");
            } while (line.length() > 3 && line.charAt(3) == '-');
            int code = Integer.parseInt(line.substring(0, 3));
            for (int c : ok) {
                if (c == code) return;
            }
            throw new IOException("SMTP error: " + line);
        }
    }
}
