package replay.app;
public final class PersonalDocumentNamesTest {
    private static void check(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        String owner="12345678-abcd-1234-abcd-123456789abc";
        // Synthetic fixture: no user account, titles or private history.
        String payload="{\"version\":2,\"records\":[]}";
        String digest=PersonalWire.digest(payload);
        String canonical="replay-personal-"+owner+"-"+digest+".json.gz";
        String normalized="replay_personal_"+owner.replace('-','_')+"_"+digest.substring(0,10)+".gz";
        check(PersonalDocumentNames.personal(canonical,owner,digest));
        check(PersonalDocumentNames.personal(normalized,owner,digest));
        check(PersonalDocumentNames.personal("replay_personal_"+owner.replace('-','_')+"_"+digest+".gz",owner,digest));
        check(!PersonalDocumentNames.personal(normalized,owner,"0".repeat(64)));
        check(!PersonalDocumentNames.personal(normalized,"aaaaaaaa-abcd-1234-abcd-123456789abc",digest));
        check(!PersonalDocumentNames.personal(normalized.replace(".gz"," (2).gz"),owner,digest));
        check(!PersonalDocumentNames.personal(normalized+".exe",owner,digest));
        check(!PersonalDocumentNames.personal("unrelated.gz",owner,digest));
        check(!PersonalDocumentNames.personal(normalized,owner,digest.substring(0,10)));
        check(PersonalDocumentNames.lyrics("replay_lyrics_"+digest.substring(0,10)+".gz",digest));
        check(PersonalDocumentNames.lyrics("replay-lyrics-"+digest+".json.gz",digest));
        check(!PersonalDocumentNames.lyrics(normalized,digest));
        check(!PersonalDocumentNames.lyrics("unrelated.gz",digest));
        check(!PersonalWire.digest(payload+" ").equals(digest));
        check(SyncPolicy.dominates(2,"a","new",1,"b","old"));
        check(SyncPolicy.dominates(2,"b","new",2,"a","old"));
        check(SyncPolicy.dominates(2,"a","same",2,"a","same"));
        check(!SyncPolicy.dominates(2,"a","different",2,"a","same"));
        check(!SyncPolicy.dominates(1,"b","old",2,"a","new"));
        check(!SyncPolicy.dominates(2,"a","old",2,"b","new"));
        System.out.println("Normalized filename, full digest and checkpoint coverage checks passed");
    }
}
