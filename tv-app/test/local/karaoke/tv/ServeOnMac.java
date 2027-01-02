package local.karaoke.tv;

import java.io.File;
import java.io.FileInputStream;

/** Runs the TV's server on a computer, for server.test.js. Start it in the project folder. */
final class ServeOnMac {
    public static void main(String[] args) throws Exception {
        KaraokeServer server = new KaraokeServer(Integer.parseInt(System.getenv("PORT")), new File(System.getenv("DATA_DIR")),
            name -> new FileInputStream(new File("public", name)), new File("tv-app/build/karaoke.apk"));
        server.start();
        System.out.println("TV code:  " + server.code());
        Thread.currentThread().join();
    }
}
