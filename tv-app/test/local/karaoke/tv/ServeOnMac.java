package local.karaoke.tv;

import java.io.File;
import java.io.FileInputStream;
import java.util.Scanner;

/** Runs the TV's server on a computer, for server.test.js. Start it in the project folder. */
final class ServeOnMac {
    public static void main(String[] args) throws Exception {
        KaraokeServer server = start();
        // setup.test.js types what the TV app would do.
        Scanner commands = new Scanner(System.in);
        while (commands.hasNextLine()) {
            switch (commands.nextLine()) {
                case "restart": server.stop(); server = start(); break;
                case "leave": server.stop(); System.out.println("left"); break;
                case "return": server.reopened(); server.start(); System.out.println("TV code:  " + server.code()); break;
                default: server.reopened(); System.out.println("reopened");
            }
        }
        Thread.currentThread().join();
    }

    private static KaraokeServer start() throws Exception {
        KaraokeServer server = new KaraokeServer(Integer.parseInt(System.getenv("PORT")), new File(System.getenv("DATA_DIR")),
            name -> new FileInputStream(new File("public", name)), new File("tv-app/build/karaoke.apk"));
        server.start();
        System.out.println("TV code:  " + server.code());
        return server;
    }
}
