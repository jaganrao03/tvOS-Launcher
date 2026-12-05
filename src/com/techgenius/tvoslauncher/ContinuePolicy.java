package com.techgenius.tvoslauncher;
final class ContinuePolicy {
    private static final java.util.regex.Pattern AUDIO_FILE = java.util.regex.Pattern.compile(
            "(?i)\\.(aac|ac3|aiff?|alac|ape|dts|flac|m4a|m4b|mp2|mp3|oga|opus|wav|wma|wv)$");
    private static final java.util.regex.Pattern VIDEO_FILE = java.util.regex.Pattern.compile(
            "(?i)\\.(3gp|asf|avi|flv|m2ts|m4v|mkv|mov|mp4|mpeg|mpg|ogv|ts|vob|webm|wmv)$");

    /** Don't infer that a VLC session is audio just because its metadata is sparse. */
    static boolean excludeAudio(String pkg, String mediaUri, String title, String artist) {
        if (!"org.videolan.vlc".equals(pkg)) return false;
        if (mediaUri != null && !mediaUri.isEmpty()) {
            try {
                java.net.URI uri = new java.net.URI(mediaUri);
                String path = uri.getPath();
                if (path != null) {
                    if ("content".equals(uri.getScheme()) && "media".equals(uri.getAuthority())) {
                        if (path.matches("/[^/]+/audio/media/[0-9]+")) return true;
                        if (path.matches("/[^/]+/video/media/[0-9]+")) return false;
                    }
                    if (AUDIO_FILE.matcher(path).find()) return true;
                    if (VIDEO_FILE.matcher(path).find()) return false;
                }
            } catch (java.net.URISyntaxException ignored) { }
        }
        // VLC TV often omits MEDIA_URI and strips the filename extension. VLC's
        // MediaUtils.getMediaArtist returns an empty string for known video, and
        // an artist (including a localized fallback) for ordinary local audio.
        if (title != null) {
            if (AUDIO_FILE.matcher(title.trim()).find()) return true;
            if (VIDEO_FILE.matcher(title.trim()).find()) return false;
        }
        return artist != null && !artist.trim().isEmpty();
    }

    static boolean excludeStoredAudio(String pkg, String link, String title, String subtitle) {
        // Legacy rows didn't retain the artist field separately. Match only the
        // observed VLC fallback, not arbitrary subtitles that might be video albums.
        return excludeAudio(pkg, link, title, "Unknown Artist".equals(subtitle) ? subtitle : "");
    }

    static boolean suppressed(long dismissedPosition, long rawPosition, boolean playing, boolean newWatch) {
        return !(playing && (newWatch || (rawPosition >= 0 && rawPosition > dismissedPosition + 30000)));
    }
    static boolean visible(long lastPlayed, long now, int days) {
        return days == 0 || now - lastPlayed <= days * 86400000L;
    }
}
