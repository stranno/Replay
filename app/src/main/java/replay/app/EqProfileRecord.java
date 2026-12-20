package replay.app;

/** Stable name-keyed definition; active output and local effects are never serialized. */
public final class EqProfileRecord {
    private EqProfileRecord(){}
    public static final String PREFIX="eqprofile:";
    public static String key(String name) throws Exception {
        if(name==null||name.trim().isEmpty()||name.length()>128||name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid EQ profile name");
        return PREFIX+PersonalWire.digest(name);
    }
    public static void validate(String key,String name,String text) throws Exception {
        if(!key(name).equals(key))throw new IllegalArgumentException("EQ profile key mismatch");
        AudioDsp.parse(text);
    }
}
