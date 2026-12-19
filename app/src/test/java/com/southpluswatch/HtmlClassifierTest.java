package com.southpluswatch;

import org.junit.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;

import static org.junit.Assert.*;

public class HtmlClassifierTest {
    private Models.CheckConfig defaultCfg() {
        Models.CheckConfig cfg = new Models.CheckConfig();
        cfg.urls = new String[]{"https://south-plus.org/register.php"};
        cfg.openPattern = AppConfig.DEFAULT_OPEN_PATTERN;
        cfg.closedPattern = AppConfig.DEFAULT_CLOSED_PATTERN;
        cfg.siteMarkers = AppConfig.DEFAULT_SITE_MARKERS;
        return cfg;
    }

    @Test
    public void closedEnglishAndChinese() {
        Models.CheckConfig cfg = defaultCfg();
        assertEquals(Models.CheckState.CLOSED,
                HtmlClassifier.classify("<html><head><title>South Plus</title></head><body>Member only knows — closed registration.</body></html>", cfg.urls[0], cfg.urls[0], cfg, "Test").state);
        assertEquals(Models.CheckState.CLOSED,
                HtmlClassifier.classify("<html><head><title>Level Plus</title></head><body>本站暂未开放注册，请稍后再试！</body></html>", cfg.urls[0], cfg.urls[0], cfg, "Test").state);
    }

    @Test
    public void blocksFalsePositiveOpenFromScriptAndHiddenInput() {
        Models.CheckConfig cfg = defaultCfg();
        assertEquals(Models.CheckState.CLOSED,
                HtmlClassifier.classify("<html><head><title>South Plus</title></head><body><script>var f='regname';</script><!-- <input name='regpwd'> -->Member only knows — closed.</body></html>", cfg.urls[0], cfg.urls[0], cfg, "Test").state);
        assertEquals(Models.CheckState.CLOSED,
                HtmlClassifier.classify("<html><head><title>South Plus</title></head><body><input type='hidden' name='regname'/>Member only knows — closed.</body></html>", cfg.urls[0], cfg.urls[0], cfg, "Test").state);
    }

    @Test
    public void openFormBeatsEmbeddedCloudflareScript() {
        Models.CheckConfig cfg = defaultCfg();
        assertEquals(Models.CheckState.OPEN,
                HtmlClassifier.classify("<html><head><title>South Plus Register</title></head><body><script>window.__cf='challenge-platform';</script><form><input type='text' name='regname'/><input type='password' name='regpwd'/></form></body></html>", cfg.urls[0], cfg.urls[0], cfg, "Test").state);
    }

    @Test
    public void detectsChunkedAndGb2312AndRfc6125Wildcard() {
        byte[] chunked = "5\r\nHello\r\n6\r\n World\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        assertEquals("Hello World", new String(HtmlClassifier.decodeChunkedBody(chunked), StandardCharsets.US_ASCII));

        Charset gb = HtmlClassifier.resolveCharset("gb2312");
        byte[] gbBytes = "<meta charset='gb2312'>暂未开放注册".getBytes(gb);
        assertTrue(HtmlClassifier.decodeHtmlBytes(gbBytes, "").contains("暂未开放注册"));

        assertTrue(HtmlClassifier.hostMatchesCertPattern("bbs.level-plus.net", "*.level-plus.net"));
        assertFalse(HtmlClassifier.hostMatchesCertPattern("a.b.level-plus.net", "*.level-plus.net"));
        assertFalse(HtmlClassifier.hostMatchesCertPattern("evil.com", "*.level-plus.net"));
    }

    @Test
    public void goldenWindowHandlesOvernightAndRejects24h() {
        Calendar c = Calendar.getInstance();
        c.set(2026, 11, 16, 0, 30, 0);
        assertTrue(AppConfig.isInTurboWindow(c, true, "22:00-01:30"));
        assertNull(AppConfig.parseGoldenRange("24:00-25:00"));
    }
}
