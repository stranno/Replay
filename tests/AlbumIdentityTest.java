package replay.app;
import java.util.*;

public final class AlbumIdentityTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        String album="Example OST";
        check(AlbumIdentity.key(album,"Artist A","Various Artists").equals(AlbumIdentity.key(" example ost ","Artist B"," various artists ")),"One soundtrack with distinct performers");
        check(!AlbumIdentity.key("Greatest Hits","Artist A","").equals(AlbumIdentity.key("Greatest Hits","Artist B","")),"Separate unrelated same-name albums");
        check(!AlbumIdentity.key(album,"Artist A","Compiler A").equals(AlbumIdentity.key(album,"Artist A","Compiler B")),"Separate different credited albums");
        check(AlbumIdentity.artist("Track artist","Album artist").equals("Album artist"),"Prefer explicit album credit");
        check(AlbumIdentity.artist("Track artist"," ").equals("Track artist"),"Track artist fallback");
        check(AlbumIdentity.titleKey(1,2,3,album).equals(AlbumIdentity.titleKey(1,2,3,"EXAMPLE OST")),"Explicit title-only grouping");
        check(!AlbumIdentity.titleKey(1,2,3,album).equals(AlbumIdentity.titleKey(1,2,4,album)),"Title-only must not combine topics");
        check(!AlbumIdentity.titleKey(1,2,3,album).equals(AlbumIdentity.titleKey(2,2,3,album)),"Title-only must not combine accounts");
        System.out.println("Album identity and compilation grouping passed");
    }
}
