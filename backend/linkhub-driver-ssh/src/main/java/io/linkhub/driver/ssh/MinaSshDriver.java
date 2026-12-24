package io.linkhub.driver.ssh;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.ServerMetrics;
import io.linkhub.common.model.SshFileEntry;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.spi.SshDriver;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.session.SessionContext;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClientFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Modern Apache MINA SSHD engine providing interactive PTY shells, SFTP file operations,
 * lightweight Linux telemetry collection, and reusable local port forwarding tunnels.
 */
@Component
public class MinaSshDriver implements SshDriver {

    private static final Logger log = LoggerFactory.getLogger(MinaSshDriver.class);

    private SshClient sshClient;
    private final ConcurrentHashMap<String, ClientSession> tunnelSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> activeForwardPorts = new ConcurrentHashMap<>();

    @PostConstruct
    public void start() {
        sshClient = SshClient.setUpDefaultClient();
        sshClient.start();
    }

    @PreDestroy
    public void stop() {
        tunnelSessions.values().forEach(this::safeCloseSession);
        tunnelSessions.clear();
        activeForwardPorts.clear();
        if (sshClient != null) {
            sshClient.stop();
        }
    }

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.SSH);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        AtomicReference<String> fingerprint = new AtomicReference<>("");
        try (ClientSession session = openAuthenticatedSession(endpoint, fingerprint)) {
            String uname = execSimple(session, "uname -srm").trim();
            long latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(
                    true,
                    latency,
                    uname.isEmpty() ? "SSH Server" : uname,
                    fingerprint.get(),
                    "SSH authenticated in " + latency + "ms",
                    Map.of("fingerprint", fingerprint.get(), "banner", uname)
            );
        } catch (Exception e) {
            return new ConnectionTestResult(
                    false,
                    System.currentTimeMillis() - start,
                    null,
                    fingerprint.get(),
                    e.getMessage(),
                    Map.of()
            );
        }
    }

    @Override
    public SshShellHandle openShell(ResolvedEndpoint endpoint, int cols, int rows) {
        try {
            ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>());
            ChannelShell channel = session.createShellChannel();
            channel.setPtyType("xterm-256color");
            channel.setPtyColumns(Math.max(40, cols));
            channel.setPtyLines(Math.max(12, rows));
            channel.setUsePty(true);
            channel.open().verify(10, TimeUnit.SECONDS);

            OutputStream stdin = channel.getInvertedIn();
            InputStream stdout = channel.getInvertedOut();

            return new SshShellHandle() {
                @Override
                public InputStream stdout() {
                    return stdout;
                }

                @Override
                public void writeInput(byte[] data) {
                    try {
                        stdin.write(data);
                        stdin.flush();
                    } catch (IOException e) {
                        throw new LinkHubException("SSH_IO_ERROR", "Failed writing to SSH PTY", e);
                    }
                }

                @Override
                public void resize(int newCols, int newRows) {
                    try {
                        channel.sendWindowChange(Math.max(20, newCols), Math.max(8, newRows));
                    } catch (IOException ignored) {}
                }

                @Override
                public boolean isOpen() {
                    return channel.isOpen() && session.isOpen();
                }

                @Override
                public void close() {
                    try { channel.close(false); } catch (Exception ignored) {}
                    safeCloseSession(session);
                }
            };
        } catch (Exception e) {
            throw new LinkHubException("SSH_SHELL_ERROR", "Failed to open SSH shell: " + e.getMessage(), e);
        }
    }

    @Override
    public List<SshFileEntry> listDirectory(ResolvedEndpoint endpoint, String remotePath) {
        String path = (remotePath == null || remotePath.isBlank()) ? "." : remotePath.trim();
        try (ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>());
             SftpClient sftp = SftpClientFactory.instance().createSftpClient(session)) {
            String canonical = sftp.canonicalPath(path);
            List<SshFileEntry> entries = new ArrayList<>();
            for (SftpClient.DirEntry entry : sftp.readDir(canonical)) {
                String name = entry.getFilename();
                if (".".equals(name) || "..".equals(name)) continue;
                SftpClient.Attributes attrs = entry.getAttributes();
                String fullPath = "/".equals(canonical) ? "/" + name : canonical + "/" + name;
                entries.add(new SshFileEntry(
                        name,
                        fullPath,
                        attrs.isDirectory(),
                        attrs.isSymbolicLink(),
                        attrs.getSize(),
                        formatPermissions(attrs.getPermissions()),
                        String.valueOf(attrs.getUserId()),
                        String.valueOf(attrs.getGroupId()),
                        attrs.getModifyTime() != null ? attrs.getModifyTime().toMillis() : 0L
                ));
            }
            entries.sort(Comparator.comparing(SshFileEntry::directory).reversed().thenComparing(SshFileEntry::name));
            return entries;
        } catch (Exception e) {
            throw new LinkHubException("SFTP_LIST_ERROR", "Failed to list directory " + path + ": " + e.getMessage(), e);
        }
    }

    @Override
    public byte[] readFile(ResolvedEndpoint endpoint, String remotePath, long maxBytes) {
        long limit = Math.max(1024, Math.min(maxBytes, 5 * 1024 * 1024));
        try (ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>());
             SftpClient sftp = SftpClientFactory.instance().createSftpClient(session);
             InputStream in = sftp.read(remotePath);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (total + n > limit) {
                    throw new LinkHubException("SFTP_FILE_TOO_LARGE", "File exceeds inline preview limit of " + (limit / 1024) + " KB");
                }
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("SFTP_READ_ERROR", "Failed to read file: " + e.getMessage(), e);
        }
    }

    @Override
    public void writeFile(ResolvedEndpoint endpoint, String remotePath, byte[] content) {
        try (ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>());
             SftpClient sftp = SftpClientFactory.instance().createSftpClient(session);
             OutputStream out = sftp.write(remotePath,
                     SftpClient.OpenMode.Write, SftpClient.OpenMode.Create, SftpClient.OpenMode.Truncate)) {
            out.write(content);
            out.flush();
        } catch (Exception e) {
            throw new LinkHubException("SFTP_WRITE_ERROR", "Failed to write file: " + e.getMessage(), e);
        }
    }

    @Override
    public void makeDirectory(ResolvedEndpoint endpoint, String remotePath) {
        try (ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>());
             SftpClient sftp = SftpClientFactory.instance().createSftpClient(session)) {
            sftp.mkdir(remotePath);
        } catch (Exception e) {
            throw new LinkHubException("SFTP_MKDIR_ERROR", "Failed to create directory: " + e.getMessage(), e);
        }
    }

    @Override
    public void deletePath(ResolvedEndpoint endpoint, String remotePath, boolean directory) {
        try (ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>());
             SftpClient sftp = SftpClientFactory.instance().createSftpClient(session)) {
            if (directory) {
                sftp.rmdir(remotePath);
            } else {
                sftp.remove(remotePath);
            }
        } catch (Exception e) {
            throw new LinkHubException("SFTP_DELETE_ERROR", "Failed to delete path: " + e.getMessage(), e);
        }
    }

    @Override
    public ServerMetrics collectMetrics(ResolvedEndpoint endpoint) {
        String cmd = """
                hostname;
                echo "---";
                uname -sr;
                echo "---";
                uptime -p 2>/dev/null || uptime;
                echo "---";
                cat /proc/loadavg 2>/dev/null || echo "0 0 0";
                echo "---";
                free -m 2>/dev/null | awk '/Mem:/ {print $2,$3}' || echo "0 0";
                echo "---";
                df -h / 2>/dev/null | awk 'NR==2 {print $5,$3"/"$2}' || echo "0% N/A"
                """;
        try (ClientSession session = openAuthenticatedSession(endpoint, new AtomicReference<>())) {
            String output = execSimple(session, cmd);
            String[] sections = output.split("---");
            String host = section(sections, 0, endpoint.effectiveHost());
            String kernel = section(sections, 1, "Linux");
            String uptime = section(sections, 2, "online");
            String[] loadParts = section(sections, 3, "0 0 0").split("\\s+");
            double l1 = parseDoubleSafe(loadParts, 0);
            double l5 = parseDoubleSafe(loadParts, 1);
            double l15 = parseDoubleSafe(loadParts, 2);

            String[] memParts = section(sections, 4, "0 0").split("\\s+");
            long memTotal = parseLongSafe(memParts, 0);
            long memUsed = parseLongSafe(memParts, 1);

            String[] diskParts = section(sections, 5, "0% N/A").split("\\s+");
            double diskPct = parseDoubleSafe(new String[]{diskParts[0].replace("%", "")}, 0);
            String diskSummary = diskParts.length > 1 ? diskParts[1] : "N/A";
            double approxCpu = Math.min(100.0, Math.round(l1 * 25.0 * 10.0) / 10.0);

            return new ServerMetrics(host, kernel, kernel, uptime, approxCpu, l1, l5, l15, memTotal, memUsed, diskPct, diskSummary);
        } catch (Exception e) {
            throw new LinkHubException("SSH_METRICS_ERROR", "Failed to collect server metrics: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized int openLocalPortForward(ResolvedEndpoint sshEndpoint, String targetHost, int targetPort) {
        String tunnelKey = sshEndpoint.profile().id() + "->" + targetHost + ":" + targetPort;
        Integer existingPort = activeForwardPorts.get(tunnelKey);
        ClientSession existingSession = tunnelSessions.get(sshEndpoint.profile().id());
        if (existingPort != null && existingSession != null && existingSession.isOpen()) {
            return existingPort;
        }
        try {
            ClientSession session = existingSession;
            if (session == null || !session.isOpen()) {
                session = openAuthenticatedSession(sshEndpoint, new AtomicReference<>());
                tunnelSessions.put(sshEndpoint.profile().id(), session);
            }
            SshdSocketAddress local = new SshdSocketAddress("127.0.0.1", 0);
            SshdSocketAddress remote = new SshdSocketAddress(targetHost, targetPort);
            SshdSocketAddress bound = session.startLocalPortForwarding(local, remote);
            activeForwardPorts.put(tunnelKey, bound.getPort());
            log.info("Opened SSH tunnel {} -> {}:{} on local port {}", sshEndpoint.profile().name(), targetHost, targetPort, bound.getPort());
            return bound.getPort();
        } catch (Exception e) {
            throw new LinkHubException("SSH_TUNNEL_ERROR", "Failed to open SSH port forward: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized void closeTunnelsFor(String sshConnectionId) {
        ClientSession session = tunnelSessions.remove(sshConnectionId);
        safeCloseSession(session);
        activeForwardPorts.keySet().removeIf(k -> k.startsWith(sshConnectionId + "->"));
    }

    @Override
    public void closeConnection(String connectionId) {
        closeTunnelsFor(connectionId);
    }

    private ClientSession openAuthenticatedSession(ResolvedEndpoint endpoint, AtomicReference<String> fingerprintOut) throws Exception {
        int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 22;
        ClientSession session = sshClient.connect(endpoint.profile().username(), endpoint.effectiveHost(), port)
                .verify(Duration.ofSeconds(10))
                .getSession();

        session.setServerKeyVerifier((clientSession, remoteAddress, serverKey) -> {
            fingerprintOut.set(KeyUtils.getFingerPrint(serverKey));
            return true;
        });

        String privateKey = endpoint.secrets().privateKey();
        if (privateKey != null && !privateKey.isBlank()) {
            String passphrase = endpoint.secrets().privateKeyPassphrase();
            FilePasswordProvider passwordProvider = (passphrase != null && !passphrase.isBlank())
                    ? FilePasswordProvider.of(passphrase)
                    : FilePasswordProvider.EMPTY;
            Iterable<KeyPair> keyPairs = SecurityUtils.loadKeyPairIdentities(
                    (SessionContext) session,
                    null,
                    new ByteArrayInputStream(privateKey.getBytes(StandardCharsets.UTF_8)),
                    passwordProvider
            );
            for (KeyPair kp : keyPairs) {
                session.addPublicKeyIdentity(kp);
            }
        }

        String password = endpoint.secrets().password();
        if (password != null && !password.isBlank()) {
            session.addPasswordIdentity(password);
        }

        session.auth().verify(Duration.ofSeconds(12));
        return session;
    }

    private String execSimple(ClientSession session, String command) throws Exception {
        try (ChannelExec channel = session.createExecChannel(command);
             ByteArrayOutputStream stdout = new ByteArrayOutputStream()) {
            channel.setOut(stdout);
            channel.open().verify(8, TimeUnit.SECONDS);
            channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), TimeUnit.SECONDS.toMillis(8));
            return stdout.toString(StandardCharsets.UTF_8);
        }
    }

    private void safeCloseSession(ClientSession session) {
        if (session != null) {
            try { session.close(false); } catch (Exception ignored) {}
        }
    }

    private String formatPermissions(int perms) {
        char[] bits = new char[9];
        int[] masks = {0400, 0200, 0100, 0040, 0020, 0010, 0004, 0002, 0001};
        char[] chars = {'r', 'w', 'x', 'r', 'w', 'x', 'r', 'w', 'x'};
        for (int i = 0; i < 9; i++) {
            bits[i] = (perms & masks[i]) != 0 ? chars[i] : '-';
        }
        return new String(bits);
    }

    private String section(String[] parts, int idx, String fallback) {
        if (idx >= parts.length) return fallback;
        String s = parts[idx].trim();
        return s.isEmpty() ? fallback : s;
    }

    private double parseDoubleSafe(String[] parts, int idx) {
        if (idx >= parts.length) return 0.0;
        try { return Double.parseDouble(parts[idx].trim()); } catch (Exception e) { return 0.0; }
    }

    private long parseLongSafe(String[] parts, int idx) {
        if (idx >= parts.length) return 0L;
        try { return Long.parseLong(parts[idx].trim()); } catch (Exception e) { return 0L; }
    }
}
