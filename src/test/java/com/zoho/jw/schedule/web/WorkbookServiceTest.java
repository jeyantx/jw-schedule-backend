package com.zoho.jw.schedule.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class WorkbookServiceTest
{
    static byte[] picture(int w, int h) throws Exception
    {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "jpg", o);
        return o.toByteArray();
    }
    static byte[] zip(Object... pairs) throws Exception
    {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o))
        {
            for (int i = 0; i < pairs.length; i += 2)
            {
                z.putNextEntry(new ZipEntry((String) pairs[i]));
                z.write(pairs[i + 1] instanceof byte[] b ? b : ((String) pairs[i + 1]).getBytes(StandardCharsets.UTF_8));
            }
        }
        return o.toByteArray();
    }
    static String week(String title, String img)
    {
        return "<html><body><h1>" + title + "</h1><div class=\"dc-icon--wheat\"><img alt=\"\" src=\"images/" + img + "\"/><h3>1. Part</h3><p>(10 min.)</p>" + "x".repeat(5000) + "SCRIPTURE</body></html>";
    }

    @Test void keepsWeekPagesInOrderWithASmallPicture() throws Exception
    {
        List<WorkbookService.Week> w = WorkbookService.unpack(zip(
                "OEBPS/images/b.jpg", picture(1200, 675),
                "OEBPS/202027002.xhtml", week("Second", "b.jpg"),
                "OEBPS/202027000.xhtml", "<h1>Cover</h1>",
                "OEBPS/202027001.xhtml", week("First", "missing.jpg"),
                "OEBPS/202027001-extracted.xhtml", week("Notes", "b.jpg")));
        assertEquals(2, w.size());
        assertTrue(w.get(0).html().startsWith("<h1>First")); assertNull(w.get(0).image());
        assertTrue(w.get(1).html().startsWith("<h1>Second"));
        assertFalse(w.get(1).html().contains("SCRIPTURE"));
        BufferedImage i = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(w.get(1).image().split(",")[1])));
        assertEquals(176, i.getWidth()); assertEquals(176, i.getHeight());
    }
    @Test void anUnreadablePictureIsSkipped() { assertNull(WorkbookService.small("no".getBytes())); assertNull(WorkbookService.small(null)); }
    @Test void smallPicturesAreNotAProblem() throws Exception { assertNotNull(WorkbookService.small(picture(40, 90))); }

    @Test void onlyTheOfficialFileHostIsFollowed()
    {
        assertEquals("cfp2.jw-cdn.org", WorkbookService.safeFile("https://cfp2.jw-cdn.org/a/x.epub").getHost());
        for (String bad : new String[] { "", "http://cfp2.jw-cdn.org/a", "https://evil.test/a", "https://jw-cdn.org.evil.test/a", "https://evil.test/.jw-cdn.org",
                "https://a@evil.test/", "https://cfp2.jw-cdn.org:8443/a", "file:///etc/passwd", "ht tp:" })
            assertThrows(ApiException.class, () -> WorkbookService.safeFile(bad), bad);
    }
    @Test void oddRequestsAreRefused()
    {
        WorkbookService s = new WorkbookService();
        for (String bad : new String[] { null, "", "2027", "202713", "202701&pub=w", "199901" }) assertThrows(ApiException.class, () -> s.get(bad, "TL"));
        assertThrows(ApiException.class, () -> s.get("202701", "X"));
    }

    /** Against the real service: run with WORKBOOK_LIVE=1. */
    @Test @EnabledIfEnvironmentVariable(named = "WORKBOOK_LIVE", matches = "1") void live() throws Exception
    {
        WorkbookService s = new WorkbookService();
        WorkbookService.Issue i = s.get("202701", "TL");
        assertEquals(8, i.weeks().size());
        assertTrue(i.weeks().stream().allMatch(w -> w.image() != null && w.image().length() < 20000));
        System.out.println("LIVE " + i.title() + " html " + i.weeks().stream().mapToInt(w -> w.html().length()).sum() + " images " + i.weeks().stream().mapToInt(w -> w.image().length()).sum());
        assertEquals(404, assertThrows(ApiException.class, () -> s.get("202702", "TL")).status().value());
    }
}
