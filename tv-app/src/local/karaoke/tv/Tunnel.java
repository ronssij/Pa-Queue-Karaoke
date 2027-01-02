package local.karaoke.tv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Passes connections to localhost on the TV through to the Mac, unchanged.
 *
 * YouTube refuses some songs (error 150) when the page's address is a bare IP, and Android
 * cannot look up the Mac's .local name. Opened through here, the page's address is localhost.
 * The Mac still sees the TV as the caller, so the TV code is needed as before.
 */
final class Tunnel {
    final int port;
    private final ServerSocket server;
    private volatile InetSocketAddress mac;

    /** The port must equal the Mac's: the server checks the address the page was opened with. */
    Tunnel(int port) throws IOException {
        this.port = port;
        server = new ServerSocket(port, 50, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        start(this::accept);
    }

    void close() {
        try { server.close(); } catch (IOException e) { /* closed anyway */ }
    }

    void sendTo(String host) {
        mac = new InetSocketAddress(host, port);
    }

    private void accept() {
        while (true) {
            try {
                Socket page = server.accept();
                start(() -> connect(page));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void connect(Socket page) {
        // Closing the page's side when the Mac is unreachable makes the page retry.
        try (page; Socket target = new Socket()) {
            target.connect(mac, 3000);
            start(() -> copy(page, target));
            copy(target, page);
        } catch (IOException e) { /* closed above */ }
    }

    /** Ends when either side closes, and closes the other. */
    private static void copy(Socket from, Socket to) {
        try (from; to) {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        } catch (IOException e) { /* the other side left */ }
    }

    private static void start(Runnable work) {
        Thread thread = new Thread(work);
        thread.setDaemon(true);
        thread.start();
    }
}
