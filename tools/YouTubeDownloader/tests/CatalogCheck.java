import espresso.youtube.CatalogKt;

class CatalogCheck {
    static String row(String id, boolean watch) {
        return "{\"musicTwoRowItemRenderer\":{\"title\":{\"runs\":[{\"text\":\"Title\"}]},\"navigationEndpoint\":{" +
            (watch ? "\"watchEndpoint\":{\"videoId\":\"" : "\"browseEndpoint\":{\"browseId\":\"") + id + "\"}}}}";
    }
    public static void main(String[] args) {
        String artist = "UCabcdefghijklmnopqrstuv";
        String[] kinds = {"song", "video", "playlist", "album", "artist"};
        String[] ids = {"aqz-KE-bpKQ", "aqz-KE-bpKQ", "VLplaylist123", "MPREalbum123", artist};
        for (int i = 0; i < kinds.length; i++) {
            String body = "{\"contents\":[" + row(ids[i], i < 2) + "," + row(ids[i], i < 2) + "," + row("invalid", false) + "]}";
            var results = CatalogKt.parseCatalogResponse(body, kinds[i]);
            if (results.size() != 1 || !results.toString().contains("\"kind\":\"" + kinds[i] + "\""))
                throw new AssertionError(kinds[i] + " " + results);
        }
        String page = "{\"contents\":[" + row(artist, false) + "," + row("MPREalbum123", false) + "," + row("aqz-KE-bpKQ", true) + "]}";
        var items = CatalogKt.parseArtistResponse(page);
        if (items.size() != 2 || items.toString().contains(artist)) throw new AssertionError("Related artist was imported as audio");
        if (!CatalogKt.parseCatalogResponse("{}", "video").isEmpty()) throw new AssertionError("Empty search");
        boolean rejected = false;
        try { CatalogKt.parseCatalogResponse("{\"error\":{}}", "artist"); } catch (IllegalStateException expected) { rejected = true; }
        if (!rejected) throw new AssertionError("API error treated as an empty result");
        System.out.println("Five categories, duplicate/invalid IDs, artist content, empty results and API errors verified.");
    }
}
