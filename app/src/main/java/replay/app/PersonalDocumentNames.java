package replay.app;

import java.util.regex.Pattern;

/** Recognize only the canonical and known Telegram-normalized document names.
 * The caption's full hash, never its filename prefix, identifies the payload. */
public final class PersonalDocumentNames {
    private static final Pattern DEVICE=Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern HASH=Pattern.compile("[0-9a-f]{64}");
    private PersonalDocumentNames() {}
    public static boolean personal(String name,String owner,String hash) {
        if(name==null||owner==null||hash==null||!DEVICE.matcher(owner).matches()||!HASH.matcher(hash).matches())return false;
        String old="replay-personal-"+owner+"-"+hash;
        String normalized="replay_personal_"+owner.replace('-','_')+"_";
        return name.equals(old+".json.gz")||name.equals(old+".gz")||
            name.equals(normalized+hash+".gz")||name.equals(normalized+hash.substring(0,10)+".gz")||
            name.equals(normalized+hash+".json.gz")||name.equals(normalized+hash.substring(0,10)+".json.gz");
    }
    public static boolean lyrics(String name,String hash) {
        if(name==null||hash==null||!HASH.matcher(hash).matches())return false;
        return name.equals("replay-lyrics-"+hash+".json.gz")||name.equals("replay-lyrics-"+hash+".gz")||
            name.equals("replay_lyrics_"+hash+".gz")||name.equals("replay_lyrics_"+hash.substring(0,10)+".gz")||
            name.equals("replay_lyrics_"+hash+".json.gz")||name.equals("replay_lyrics_"+hash.substring(0,10)+".json.gz");
    }
}
