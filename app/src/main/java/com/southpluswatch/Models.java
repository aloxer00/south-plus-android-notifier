package com.southpluswatch;

import java.util.ArrayList;
import java.util.List;

public final class Models {
    public enum CheckState {
        IDLE, OPEN, CLOSED, CHANGED, ERROR
    }

    public static final class CheckConfig {
        public String[] urls;
        public String openPattern;
        public String closedPattern;
        public String siteMarkers;
        public String proxy;
        public boolean useDoH;
        public boolean tryNonVpnFallback;
        public boolean useWebViewFallback;
        public boolean checkAllMirrors;
    }

    public static final class HttpFetchResult {
        public String html = "";
        public String finalUrl = "";
        public int statusCode = 0;
    }

    public static final class FetchOutcome {
        public CheckState state = CheckState.ERROR;
        public String activeUrl = "";
        public String finalUrl = "";
        public String title = "";
        public String bodySnippet = "";
        public String rawHtml = "";
        public String reason = "";
        public String engineUsed = "";
        public long elapsedMs = 0;
        public boolean metaRefreshDetected = false;

        public String bestUrl() {
            return (finalUrl != null && !finalUrl.isEmpty()) ? finalUrl : activeUrl;
        }
    }

    public static final class MirrorStatus {
        public String url = "";
        public String host = "";
        public CheckState state = CheckState.IDLE;
        public long elapsedMs = 0;
        public String engineUsed = "";
        public String reason = "";
    }

    public static final class CheckBatchResult {
        public FetchOutcome chosen;
        public final List<MirrorStatus> mirrors = new ArrayList<>();
    }

    public static final class LogEntry {
        public final String level;
        public final String line;

        public LogEntry(String level, String line) {
            this.level = level;
            this.line = line;
        }
    }
}
