package com.techgenius.tvoslauncher;

public class VlcContinuePolicyTest {
    private static void expect(boolean expected, String pkg, String uri, String title) {
        expect(expected, pkg, uri, title, "");
    }

    private static void expect(boolean expected, String pkg, String uri, String title, String artist) {
        if (ContinuePolicy.excludeAudio(pkg, uri, title, artist) != expected) {
            throw new AssertionError(pkg + " / " + uri + " / " + title);
        }
    }

    public static void main(String[] args) {
        String vlc = "org.videolan.vlc";
        expect(true, vlc, "", "CW-Audio-Check.mp3");
        expect(true, vlc, "https://example.invalid/An%20Album/TRACK.FLAC?x=1#t=20", "Track name");
        expect(true, vlc, "file:///music/track.m4a", "A title ending in .mp4");
        expect(false, vlc, "file:///movies/The%20Film.mp4", "An odd title.mp3");
        expect(false, vlc, "file:///movies/The%20Film.mkv?lang=en", "The Film");
        expect(false, vlc, "", "CW Video Check");
        expect(false, vlc, "https://example.invalid/manifest.m3u8?name=a.mp3", "Live stream");
        expect(false, vlc, "file:///movies/clip.ogg", "Clip.ogg");
        expect(false, vlc, "content://media/external/video/media/42", "A title.mp3");
        expect(true, vlc, "content://media/external/audio/media/42", "Tagged title");
        expect(false, "some.other.player", "file:///media/a.mp3", "a.mp3");
        expect(true, vlc, "", "CW-Audio-Check", "Unknown Artist");
        expect(true, vlc, "", "Tagged song", "An artist");
        expect(false, vlc, "", "Feature.MKV", "An artist");
        expect(false, vlc, "file:///movies/The%20Film.mp4", "Feature", "Unknown Artist");
        expect(false, "some.other.player", "", "A video", "An artist");
        if (!ContinuePolicy.excludeStoredAudio(vlc, "", "CW-Audio-Check", "Unknown Artist")
                || ContinuePolicy.excludeStoredAudio(vlc, "", "A video", "Unknown Album")
                || ContinuePolicy.excludeStoredAudio(vlc, "file:///movies/clip.mp4", "A video", "Unknown Artist")) {
            throw new AssertionError("legacy VLC history filter");
        }
        System.out.println("VLC media policy: all 19 cases passed");
    }
}
