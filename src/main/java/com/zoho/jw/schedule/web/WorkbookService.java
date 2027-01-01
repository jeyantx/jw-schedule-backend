package com.zoho.jw.schedule.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads an issue of the Meeting Workbook — the EPUB file jw.org offers to everyone — and returns
 * the week pages with each week's picture. Browsers can't fetch that file themselves (its host sends no
 * CORS header), which is the only reason this is on the server.
 *
 * The file's address changes, so jw.org's own link service is asked for it every time. Nothing is
 * stored: an issue is fetched again if this instance has been restarted since.
 */
@Service
public class WorkbookService
{
    public record Week(String html, String image) {}
    public record Issue(String issue, String lang, String title, String modified, List<Week> weeks) {}

    private static final Logger LOGGER = Logger.getLogger(WorkbookService.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LINKS = "https://b.jw-cdn.org/apis/pub-media/GETPUBMEDIALINKS?pub=mwb&fileformat=EPUB&output=json&alllangs=0";
    private static final String USER_AGENT = "congregation-schedule-app/1.0";
    private static final int MAX_FILE = 30 * 1024 * 1024, MAX_ENTRY = 10 * 1024 * 1024, MAX_UNPACKED = 90 * 1024 * 1024;
    private static final int PICTURE = 176;
    private static final long KEEP_MS = Duration.ofHours(6).toMillis();

    private static final Pattern PAGE = Pattern.compile("(?:.*/)?(\\d{6,})\\.xhtml");
    private static final Pattern PICTURE_FILE = Pattern.compile("(?:.*/)?([^/]+\\.(?:jpe?g|png))", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRST_IMG = Pattern.compile("<img\\b[^>]*\\bsrc=\"(?:[^\"]*/)?([^\"/]+)\"");

    private record Kept(Issue issue, long until) {}

    private final Map<String, Kept> kept = new ConcurrentHashMap<>();
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10)).build();

    public Issue get(String issue, String lang) throws Exception
    {
        if (issue == null || !issue.matches("20\\d{2}(0[1-9]|1[0-2])")) throw ApiException.badRequest("issue must look like 202701");
        if (!"TL".equals(lang) && !"E".equals(lang)) throw ApiException.badRequest("lang must be TL or E");

        String key = issue + lang;
        Kept k = kept.get(key);
        if (k != null && k.until() > System.currentTimeMillis()) return k.issue();

        HttpResponse<byte[]> links = fetch(URI.create(LINKS + "&issue=" + issue + "&langwritten=" + lang), Duration.ofSeconds(15));
        if (links.statusCode() == 404) throw ApiException.notFound("This workbook is not available yet.");
        if (links.statusCode() != 200) throw unavailable("link service answered " + links.statusCode());

        JsonNode answer = JSON.readTree(links.body());
        JsonNode entry = answer.path("files").path(lang).path("EPUB").path(0);
        URI file = safeFile(entry.path("file").path("url").asText(""));

        HttpResponse<byte[]> res = fetch(file, Duration.ofSeconds(40));
        if (res.statusCode() != 200) throw unavailable("file answered " + res.statusCode());
        byte[] epub = res.body();
        if (epub.length > MAX_FILE) throw unavailable("file is too large");
        String expected = entry.path("file").path("checksum").asText("");
        if (!expected.isEmpty() && !expected.equalsIgnoreCase(md5(epub))) throw unavailable("file did not arrive intact");

        Issue out = new Issue(issue, lang, answer.path("formattedDate").asText(""), entry.path("file").path("modifiedDatetime").asText(""), unpack(epub));
        if (out.weeks().isEmpty()) throw unavailable("no week pages in the file");
        if (kept.size() > 5) kept.clear();
        kept.put(key, new Kept(out, System.currentTimeMillis() + KEEP_MS));
        LOGGER.info("workbook " + key + ": " + out.weeks().size() + " pages, " + epub.length + " bytes");
        return out;
    }

    private HttpResponse<byte[]> fetch(URI uri, Duration timeout)
    {
        try
        {
            return client.send(HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", USER_AGENT).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
        }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable("interrupted"); }
        catch (IOException e) { throw unavailable(e.getClass().getSimpleName()); }
    }

    private static ApiException unavailable(String why)
    {
        LOGGER.warning("workbook: " + why);
        return new ApiException(HttpStatus.BAD_GATEWAY, "The workbook could not be downloaded (" + why + ").");
    }

    /** The address comes from an outside answer: accept only jw.org's own file host. */
    static URI safeFile(String url)
    {
        URI u;
        try { u = URI.create(url); } catch (IllegalArgumentException e) { throw unavailable("unexpected answer"); }
        String host = u.getHost();
        if (!"https".equals(u.getScheme()) || host == null || !host.endsWith(".jw-cdn.org") || u.getPort() != -1 || u.getUserInfo() != null)
            throw unavailable("unexpected answer");
        return u;
    }

    /** Week pages in order, each cut down to its programme, with its first picture made small. */
    static List<Week> unpack(byte[] epub) throws IOException
    {
        Map<String, String> pages = new TreeMap<>();
        Map<String, byte[]> pictures = new HashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(epub)))
        {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; )
            {
                Matcher page = PAGE.matcher(e.getName()), pic = PICTURE_FILE.matcher(e.getName());
                boolean isPage = page.matches(), isPic = !isPage && pic.matches();
                if (!isPage && !isPic) continue;
                byte[] data = zip.readNBytes(MAX_ENTRY + 1);
                total += data.length;
                if (data.length > MAX_ENTRY || total > MAX_UNPACKED) throw unavailable("file is too large");
                if (isPage) pages.put(page.group(1), new String(data, StandardCharsets.UTF_8));
                else pictures.put(pic.group(1), data);
            }
        }
        List<Week> out = new ArrayList<>();
        for (String html : pages.values())
        {
            if (!html.contains("dc-icon--wheat")) continue;          // cover, Memorial reading schedule
            Matcher img = FIRST_IMG.matcher(html);
            out.add(new Week(programme(html), img.find() ? small(pictures.get(img.group(1))) : null));
        }
        return out;
    }

    /** From the heading to just past the last part; the Bible text and footnotes below are not needed. */
    private static String programme(String html)
    {
        int from = Math.max(0, html.indexOf("<h1")), last = html.lastIndexOf("<h3");
        return html.substring(from, last < from ? html.length() : Math.min(html.length(), last + 400));
    }

    /** A square JPEG of the middle of the picture, as a data: URI; null when it can't be read. */
    static String small(byte[] data)
    {
        if (data == null) return null;
        try
        {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
            if (src == null) return null;
            int side = Math.min(src.getWidth(), src.getHeight()), x = (src.getWidth() - side) / 2, y = (src.getHeight() - side) / 2;
            // halve step by step: one big jump would look jagged
            BufferedImage cur = src.getSubimage(x, y, side, side);
            for (int s = side; s != PICTURE; cur = scale(cur, s)) s = Math.max(PICTURE, s / 2);
            if (cur.getType() != BufferedImage.TYPE_INT_RGB) cur = scale(cur, PICTURE);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageWriter w = ImageIO.getImageWritersByFormatName("jpg").next();
            ImageWriteParam p = w.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.82f);
            try (var ios = ImageIO.createImageOutputStream(out)) { w.setOutput(ios); w.write(null, new IIOImage(cur, null, null), p); }
            finally { w.dispose(); }
            return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        }
        catch (Exception | LinkageError e) { LOGGER.log(Level.WARNING, "workbook picture skipped", e); return null; }
    }

    private static BufferedImage scale(BufferedImage from, int side)
    {
        BufferedImage to = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = to.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(from, 0, 0, side, side, null);
        g.dispose();
        return to;
    }

    private static String md5(byte[] b) throws Exception
    {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("MD5").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }
}
