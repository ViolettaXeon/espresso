import com.sun.net.httpserver.HttpServer;
import espresso.youtube.MediaKt;
import okhttp3.OkHttpClient;
import java.nio.file.*;
import java.net.*;
import java.util.*;

class RangeCheck {
    public static void main(String[] args) throws Exception {
        byte[] audio = new byte[1400000];
        new Random(42).nextBytes(audio);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/audio", exchange -> {
            String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int first = Integer.parseInt(range[0]);
            int last = Math.min(Integer.parseInt(range[1]), audio.length - 1);
            exchange.getResponseHeaders().add("Content-Type", "audio/webm");
            exchange.getResponseHeaders().add("Content-Range", "bytes " + first + "-" + last + "/" + audio.length);
            exchange.sendResponseHeaders(206, last - first + 1);
            try (var body = exchange.getResponseBody()) { body.write(audio, first, last - first + 1); }
        });
        server.createContext("/full", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "audio/mp4");
            exchange.sendResponseHeaders(200, audio.length);
            try (var body = exchange.getResponseBody()) { body.write(audio); }
        });
        server.createContext("/bad", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "audio/webm");
            exchange.getResponseHeaders().add("Content-Range", "bytes 50-99/100");
            exchange.sendResponseHeaders(206, 50);
            try (var body = exchange.getResponseBody()) { body.write(new byte[50]); }
        });
        server.start();
        var output = Files.createTempFile("espresso-range-", ".bin");
        var http = new OkHttpClient();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            for (String path : new String[] {"/audio", "/full"}) {
                MediaKt.saveDirectAudio(http, base + path, Map.of(), (long)audio.length, 524288, output);
                if (!Arrays.equals(audio, Files.readAllBytes(output))) throw new AssertionError("Corrupted " + path);
            }
            boolean rejected = false;
            try { MediaKt.saveDirectAudio(http, base + "/bad", Map.of(), null, 524288, output); }
            catch (IllegalStateException expected) { rejected = true; }
            if (!rejected) throw new AssertionError("Invalid range accepted");
            System.out.println("HTTP 200, multi-part 206 and invalid-range checks passed.");
        } finally {
            server.stop(0);
            Files.deleteIfExists(output);
            http.dispatcher().executorService().shutdown();
            http.connectionPool().evictAll();
        }
    }
}
