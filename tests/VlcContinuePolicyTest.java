package com.techgenius.tvoslauncher;

public class VlcContinuePolicyTest {
    private static void expect(boolean expected, String pkg, String uri, String title) {
        if (ContinuePolicy.excludeAudio(pkg, uri, title) != expected) {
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
        System.out.println("VLC media policy: all 11 cases passed");
    }
}
