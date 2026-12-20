package replay.app;

public final class EqProfileRecordTest {
    private static void require(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        String name="Auriculares – José";
        String key=EqProfileRecord.key(name);
        require(key.startsWith("eqprofile:")&&key.length()==74);
        require(key.equals(EqProfileRecord.key(name)));
        require(!key.equals(EqProfileRecord.key("Auriculares")));
        EqProfileRecord.validate(key,name,"Preamp: -3 dB\nFilter 1: ON PK Fc 100 Hz Gain 2 dB Q 1.0");
        EqProfileRecord.validate(key,name,"");
        for(String invalid:new String[]{"", "   ","bad\nname","x".repeat(129)}){
            try{EqProfileRecord.key(invalid);throw new AssertionError("invalid name accepted");}catch(IllegalArgumentException expected){}
        }
        try{EqProfileRecord.validate(key,"Different","");throw new AssertionError("mismatch");}catch(IllegalArgumentException expected){}
        try{EqProfileRecord.validate(key,name,"Preamp: 9999 dB");throw new AssertionError("invalid EQ");}catch(IllegalArgumentException expected){}
        try{EqProfileRecord.validate(key,name,"#".repeat(16385));throw new AssertionError("large EQ");}catch(IllegalArgumentException expected){}
        System.out.println("EQ definition validation OK");
    }
}
