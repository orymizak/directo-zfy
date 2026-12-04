package com.directozfy.core.online;


import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.directozfy.core.online.HttpClientProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Fotos del artista para la "Portada dinámica", desde Wikimedia Commons (sin clave ni registro).
 *
 * 1) Wikidata: el primer elemento que coincide con el nombre y tiene ID de artista de
 *    MusicBrainz (P434), para no confundirlo con otra cosa del mismo nombre.
 * 2) Su imagen principal (P18) y los archivos de su categoría de Commons (P373).
 * 3) Solo fotos JPEG/PNG apaisadas de al menos 1000 px; se piden escaladas a 1280 px.
 *
 * Cada imagen lleva autor y licencia: las licencias CC exigen atribución y se muestra en pantalla.
 * Comprobado el 01-12-2026 contra la API pública (Daft Punk → Q185828, categoría "Daft Punk").
 */
public final class ArtistImages {

    private ArtistImages() {}

    public static final class Image {
        @NonNull public final String url;
        @NonNull public final String author;
        @NonNull public final String license;
        /** Nombre del archivo en Commons (sin "File:"), para el crédito. */
        @NonNull public final String file;

        Image(@NonNull String url, @NonNull String author, @NonNull String license, @NonNull String file) {
            this.url = url;
            this.author = author;
            this.license = license;
            this.file = file;
        }
    }

    /**
     * Fotos mostradas en esta sesión (la más reciente primero, sin repetir). El reproductor no
     * lleva texto encima: el crédito de cada foto (autor · licencia · archivo) va en
     * Configuración › Acerca de › Créditos.
     */
    private static final java.util.LinkedList<Image> SHOWN = new java.util.LinkedList<>();
    private static final int SHOWN_MAX = 12;

    public static synchronized void markShown(@NonNull Image img) {
        for (java.util.Iterator<Image> it = SHOWN.iterator(); it.hasNext(); ) {
            if (it.next().url.equals(img.url)) it.remove();
        }
        SHOWN.addFirst(img);
        while (SHOWN.size() > SHOWN_MAX) SHOWN.removeLast();
    }

    @NonNull
    public static synchronized List<Image> shown() {
        return new ArrayList<>(SHOWN);
    }

    public interface Callback {
        /** En el hilo principal; lista vacía si no hay fotos (o falló la red). */
        void onImages(@NonNull String artist, @NonNull List<Image> images);
    }

    private static final int MAX_IMAGES = 10;
    private static final int THUMB_WIDTH = 1280;
    private static final java.util.Map<String, List<Image>> CACHE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, List<Image>>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, List<Image>> eldest) {
                    return size() > 40;
                }
            });
    private static volatile java.util.concurrent.Executor callbacks = Runnable::run;

    /** Dónde se entregan los callbacks (en la TV, el hilo principal); por defecto, el hilo que los produce. */
    public static void setCallbackExecutor(@NonNull java.util.concurrent.Executor executor) {
        callbacks = executor;
    }
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "directo-zfy-artist-images");
        t.setDaemon(true);
        return t;
    });

    /** Busca (o toma de la caché) las fotos de {@code rawArtist}. */
    public static void fetch(@Nullable String rawArtist, @NonNull Callback cb) {
        String artist = cleanArtist(rawArtist);
        if (artist.isEmpty()) {
            callbacks.execute(() -> cb.onImages("", Collections.emptyList()));
            return;
        }
        String key = artist.toLowerCase(Locale.ROOT);
        List<Image> cached = CACHE.get(key);
        if (cached != null) {
            callbacks.execute(() -> cb.onImages(artist, cached));
            return;
        }
        try {
            EXEC.execute(() -> {
                List<Image> found;
                try {
                    found = load(artist);
                } catch (Exception e) {
                    found = Collections.emptyList();
                }
                CACHE.put(key, found);
                final List<Image> out = found;
                callbacks.execute(() -> cb.onImages(artist, out));
            });
        } catch (Exception e) {
            callbacks.execute(() -> cb.onImages(artist, Collections.emptyList()));
        }
    }

    /** Nombre utilizable: sin "- Topic", "VEVO" ni "Official". */
    @NonNull
    public static String cleanArtist(@Nullable String raw) {
        if (raw == null) return "";
        String a = raw.trim();
        a = a.replaceAll("(?i)\\s*-\\s*topic$", "");
        a = a.replaceAll("(?i)vevo$", "");
        a = a.replaceAll("(?i)\\s*\\(?official\\)?$", "");
        a = a.trim();
        if (a.equalsIgnoreCase("unknown") || a.equalsIgnoreCase("desconocido")
                || a.equalsIgnoreCase("<unknown>") || a.equalsIgnoreCase("various artists")) return "";
        return a;
    }

    /** Solo el primer artista de "A feat. B", "A & B", "A, B", "A x B" (si el nombre completo no da nada). */
    @NonNull
    static String firstArtist(@NonNull String artist) {
        return artist.split("(?i)\\s+(feat\\.?|ft\\.?|featuring|x|vs\\.?|with)\\s+|\\s*[,&/;+]\\s*")[0].trim();
    }

    @WorkerThread
    @Nullable
    private static String findArtistItem(@NonNull String name) throws Exception {
        JSONObject search = getJson("https://www.wikidata.org/w/api.php?action=query&list=search"
                + "&srlimit=1&format=json&srsearch=" + enc(name + " haswbstatement:P434"));
        JSONObject query = search.optJSONObject("query");
        JSONArray hits = query == null ? null : query.optJSONArray("search");
        if (hits == null || hits.length() == 0) return null;
        String qid = hits.getJSONObject(0).optString("title", "");
        return qid.startsWith("Q") ? qid : null;
    }

    @WorkerThread
    @NonNull
    private static List<Image> load(@NonNull String artist) throws Exception {
        // 1) Elemento de Wikidata con ID de artista de MusicBrainz ("Simon & Garfunkel" entero;
        //    si no aparece, el primer artista de una colaboración).
        String qid = findArtistItem(artist);
        String first = firstArtist(artist);
        String usedName = artist;
        if (qid == null && !first.isEmpty() && !first.equalsIgnoreCase(artist)) {
            qid = findArtistItem(first);
            usedName = first;
        }
        if (qid == null) return Collections.emptyList();

        // 2) Imagen principal (P18) y categoría de Commons (P373).
        JSONObject claims = getJson("https://www.wikidata.org/w/api.php?action=wbgetclaims"
                + "&format=json&entity=" + enc(qid)).optJSONObject("claims");
        String mainFile = claims == null ? null : firstString(claims, "P18");
        String category = claims == null ? null : firstString(claims, "P373");

        // Palabras del nombre que deben aparecer en el nombre del archivo (la categoría y hasta
        // "representa a" traen fotos de otros: teloneros, protestas, discos, "Martin Jackson"…).
        List<String> tokens = nameTokens(usedName);

        List<Image> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        String props = "&prop=imageinfo&iiprop=url|size|mime|extmetadata&iiurlwidth=" + THUMB_WIDTH
                + "&iiextmetadatafilter=LicenseShortName|Artist&format=json";
        // La imagen principal la eligen los editores de Wikidata: se acepta sin filtro de nombre.
        if (mainFile != null) {
            collect(getJson("https://commons.wikimedia.org/w/api.php?action=query&titles="
                    + enc("File:" + mainFile) + props), out, seen, null);
        }
        // 3) Fotos marcadas en Commons como "representa a" (P180) ese elemento: la fuente más
        //    fiable. Comprobado el 01-12-2026: Michael Jackson (Q2831) → 14 fotos suyas tras el
        //    filtro (sin vinilos, el musical ni protestas); Metallica → 8; Daft Punk → 4.
        List<Image> more = new ArrayList<>();
        collect(getJson("https://commons.wikimedia.org/w/api.php?action=query"
                + "&generator=search&gsrnamespace=6&gsrlimit=50&gsrsearch="
                + enc("haswbstatement:P180=" + qid + " filetype:bitmap") + props), more, seen, tokens);
        // 4) Pocas: la categoría, con el mismo filtro.
        if (more.size() < 4 && category != null) {
            collect(getJson("https://commons.wikimedia.org/w/api.php?action=query"
                    + "&generator=categorymembers&gcmtype=file&gcmlimit=50&gcmtitle="
                    + enc("Category:" + category) + props), more, seen, tokens);
        }
        Collections.shuffle(more);
        out.addAll(more);
        return out.size() > MAX_IMAGES ? new ArrayList<>(out.subList(0, MAX_IMAGES)) : out;
    }

    /** Archivos que no son fotos del artista: discos, carteles, homenajes, protestas… */
    private static final java.util.regex.Pattern NOT_A_PHOTO = java.util.regex.Pattern.compile(
            "\\b(vinyl|vinilo|single|side a|cover|portada|album|poster|cartel|logo|signature|firma"
                    + "|autograph|grave|tomb|tumba|statue|estatua|mural|graffiti|wax|cera|tribute"
                    + "|homenaje|impersonat\\w*|imitador|protest\\w*|marcha|memorial|ticket|stamp"
                    + "|sello|musical|billboard|sticker|flyer|setlist|book|libro|magazine|revista"
                    + "|record|disco|cd|lp|7 inch|12 inch|cassette|merch\\w*|t shirt|shirt)\\b");

    /** Minúsculas, sin acentos y solo letras/números separados por espacios. */
    @NonNull
    static String normalize(@NonNull String s) {
        String n = java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return n.replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** Palabras significativas del nombre ("Michael Jackson" → michael, jackson). */
    @NonNull
    static List<String> nameTokens(@NonNull String name) {
        List<String> out = new ArrayList<>();
        for (String t : normalize(name).split(" ")) {
            if (t.length() < 2) continue;
            if (t.equals("the") || t.equals("and") || t.equals("los") || t.equals("las")
                    || t.equals("el") || t.equals("la") || t.equals("de") || t.equals("y")) continue;
            out.add(t);
        }
        return out;
    }

    /** ¿El nombre del archivo (sin "File:") es de una foto de ese artista? */
    static boolean titleMatches(@NonNull String fileTitle, @Nullable List<String> tokens) {
        if (tokens == null) return true;
        String t = normalize(fileTitle.replaceFirst("^(?i)file:", "").replaceAll("\\.[A-Za-z0-9]+$", ""));
        if (NOT_A_PHOTO.matcher(t).find()) return false;
        // Todas las palabras del nombre (así "Martin Jackson" no pasa por "Michael Jackson").
        // Se admiten pegadas ("MetallicaO2221017") con contains.
        for (String tok : tokens) if (!t.contains(tok)) return false;
        return true;
    }

    private static void collect(@NonNull JSONObject json, @NonNull List<Image> out,
                                @NonNull List<String> seen, @Nullable List<String> tokens) {
        JSONObject query = json.optJSONObject("query");
        JSONObject pages = query == null ? null : query.optJSONObject("pages");
        if (pages == null) return;
        JSONArray names = pages.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            JSONObject page = pages.optJSONObject(names.optString(i));
            JSONArray infos = page == null ? null : page.optJSONArray("imageinfo");
            JSONObject ii = infos == null || infos.length() == 0 ? null : infos.optJSONObject(0);
            if (ii == null) continue;
            String fileTitle = page.optString("title", "");
            if (!titleMatches(fileTitle, tokens)) continue;
            String mime = ii.optString("mime", "");
            int w = ii.optInt("width", 0);
            int h = ii.optInt("height", 0);
            if (!("image/jpeg".equals(mime) || "image/png".equals(mime))) continue;
            // Apaisadas y con calidad suficiente para la TV.
            if (w < 1000 || h <= 0 || w < h * 1.15f) continue;
            String url = ii.optString("thumburl", ii.optString("url", ""));
            if (url.isEmpty() || seen.contains(url)) continue;
            JSONObject em = ii.optJSONObject("extmetadata");
            String author = stripHtml(meta(em, "Artist"));
            String license = stripHtml(meta(em, "LicenseShortName"));
            seen.add(url);
            out.add(new Image(url, author, license,
                    fileTitle.replaceFirst("^(?i)file:", "")));
        }
    }

    @NonNull
    private static String meta(@Nullable JSONObject em, @NonNull String name) {
        JSONObject o = em == null ? null : em.optJSONObject(name);
        return o == null ? "" : o.optString("value", "");
    }

    @NonNull
    private static String stripHtml(@NonNull String s) {
        String t = s.replaceAll("<[^>]*>", " ").replace("&amp;", "&").replace("&nbsp;", " ")
                .replace("&quot;", "\"").replace("&#39;", "'").replaceAll("\\s+", " ").trim();
        return t.length() > 60 ? t.substring(0, 57) + "…" : t;
    }

    @Nullable
    private static String firstString(@NonNull JSONObject claims, @NonNull String prop) {
        JSONArray arr = claims.optJSONArray(prop);
        if (arr == null || arr.length() == 0) return null;
        JSONObject snak = arr.optJSONObject(0) == null ? null : arr.optJSONObject(0).optJSONObject("mainsnak");
        JSONObject dv = snak == null ? null : snak.optJSONObject("datavalue");
        String v = dv == null ? null : dv.optString("value", null);
        return v == null || v.isEmpty() ? null : v;
    }

    @NonNull
    private static String enc(@NonNull String s) throws Exception {
        return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
    }

    @NonNull
    private static JSONObject getJson(@NonNull String url) throws Exception {
        // Wikimedia pide un User-Agent identificable: el mismo que ya usa la app con MusicBrainz.
        Request req = new Request.Builder().url(url)
                .header("User-Agent", HttpClientProvider.userAgent())
                .header("Accept", "application/json")
                .build();
        try (Response resp = HttpClientProvider.getSharedClient().newCall(req).execute()) {
            ResponseBody body = resp.body();
            if (!resp.isSuccessful() || body == null) throw new java.io.IOException("HTTP " + resp.code());
            return new JSONObject(body.string());
        }
    }
}
