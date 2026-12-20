package replay.app;
public final class AudioEventPolicyTest {
    private static void check(boolean value){if(!value)throw new AssertionError();}
    private static AudioEventPolicy.Snapshot s(int id,String unique,String path,long offset,long prefix,long downloaded,boolean active,boolean complete){
        return new AudioEventPolicy.Snapshot(id,unique,path,1000,offset,prefix,downloaded,active,complete);
    }
    public static void main(String[] args){
        AudioEventPolicy.Snapshot old=s(1,"unique","audio",0,100,100,true,false);
        check(AudioEventPolicy.compatible(old,s(1,"unique","audio",0,200,200,true,false)));
        check(AudioEventPolicy.compatible(old,s(1,"unique","audio",0,100,100,true,false)));
        check(AudioEventPolicy.compatible(old,s(1,"unique","audio",0,1000,1000,false,true)));
        check(!AudioEventPolicy.compatible(old,s(2,"unique","audio",0,200,200,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"different","audio",0,200,200,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","different",0,200,200,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",300,200,300,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",0,99,200,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",0,200,99,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",0,1001,1000,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",0,200,200,false,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","",0,200,200,true,false)));
        check(!AudioEventPolicy.compatible(old,new AudioEventPolicy.Snapshot(1,"unique","audio",2000,0,200,200,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",0,200,150,true,false)));
        check(!AudioEventPolicy.compatible(old,s(1,"unique","audio",0,200,200,false,true)));
        System.out.println("Audio event compatibility checks passed");
    }
}
