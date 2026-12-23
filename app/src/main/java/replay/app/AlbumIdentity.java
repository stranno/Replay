package replay.app;

import java.util.Locale;

/** Album identity is independent of the performer of an individual track. */
public final class AlbumIdentity {
    private AlbumIdentity() {}
    public static String artist(String trackArtist,String albumArtist){
        return albumArtist.trim().isEmpty()?trackArtist.trim():albumArtist.trim();
    }
    private static String norm(String text){return text.trim().toLowerCase(Locale.ROOT);}
    public static String key(String album,String trackArtist,String albumArtist){
        return norm(artist(trackArtist,albumArtist))+"\u0000"+norm(album);
    }
    /** Explicit opt-in for inconsistently tagged compilations, confined to a source. */
    public static String titleKey(long account,long chat,long topic,String album){
        return account+"/"+chat+"/"+topic+"\u0000"+norm(album);
    }
}
