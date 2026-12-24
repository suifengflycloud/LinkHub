package io.linkhub.spi;

import io.linkhub.common.model.ServerMetrics;
import io.linkhub.common.model.SshFileEntry;
import java.io.Closeable;
import java.io.InputStream;
import java.util.List;

public interface SshDriver extends DataSourceDriver {

    SshShellHandle openShell(ResolvedEndpoint endpoint, int cols, int rows);

    List<SshFileEntry> listDirectory(ResolvedEndpoint endpoint, String remotePath);

    byte[] readFile(ResolvedEndpoint endpoint, String remotePath, long maxBytes);

    void writeFile(ResolvedEndpoint endpoint, String remotePath, byte[] content);

    void makeDirectory(ResolvedEndpoint endpoint, String remotePath);

    void deletePath(ResolvedEndpoint endpoint, String remotePath, boolean directory);

    ServerMetrics collectMetrics(ResolvedEndpoint endpoint);

    int openLocalPortForward(ResolvedEndpoint sshEndpoint, String targetHost, int targetPort);

    void closeTunnelsFor(String sshConnectionId);

    interface SshShellHandle extends Closeable {
        InputStream stdout();

        void writeInput(byte[] data);

        void resize(int cols, int rows);

        boolean isOpen();
    }
}
