package replay.app;

import java.util.*;

public final class QualityVariantsTest {
    private static QualityVariants.Entry t(String key,String scope,String title,String artist,String album,String file,String format,int seconds,long bytes) {
        return new QualityVariants.Entry(key,scope,title,artist,album,file,format,seconds,bytes);
    }
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        check(QualityVariants.norm("  EL\tMA\u0301S\u00A0SUCIO\u202F").equals("el más sucio"),"Unicode normalization and non-breaking spaces");
        check(QualityVariants.norm("\u0085Foo\u2028\u2003Bar\u0085").equals("foo bar"),"Unicode separators, including NEL");
        check(QualityVariants.norm("\u2002\t\u0085").isEmpty(),"Whitespace-only metadata");
        check(QualityVariants.norm("Música 🎵").equals("música 🎵"),"Supplementary characters preserved");
        var unicodeFlac=t("u1","a","\u2003El más\u00A0sucio","Marea","Álbum","song.flac","FLAC",248,40000000);
        var unicodeMp3=t("u2","a","EL MA\u0301S\tSUCIO","MAREA","Álbum","song.mp3","MP3",248,4000000);
        check(QualityVariants.groups(Arrays.asList(unicodeFlac,unicodeMp3)).size()==1,"Unicode variant grouping");
        var flac=t("1","a","El más sucio","Marea","Álbum","song.flac","FLAC",248,40000000);
        var mp3=t("2","a","EL MÁS SUCIO"," MAREA ","Álbum","song.mp3","MP3",249,4000000);
        var ogg=t("3","a","El más sucio","Marea","Álbum","song.ogg","OGG",248,5000000);
        var live=t("4","a","El más sucio (Live)","Marea","Álbum","song.flac","FLAC",248,40000000);
        var album=t("5","a","El más sucio","Marea","Otro","song.flac","FLAC",248,40000000);
        var other=t("6","b","El más sucio","Marea","Álbum","song.flac","FLAC",248,40000000);
        var duration=t("7","a","El más sucio","Marea","Álbum","song.flac","FLAC",254,40000000);
        var unknown=t("8","a","El más sucio","","Álbum","song.flac","FLAC",248,40000000);
        var groups=QualityVariants.groups(Arrays.asList(unknown,live,flac,album,mp3,other,ogg,duration));
        check(groups.size()==6,"Only three compatible variants should group");
        var pair=groups.stream().filter(g->g.size()==3).findFirst().orElseThrow();
        check(QualityVariants.choose(pair,false)==flac,"Lossless high");
        check(QualityVariants.choose(pair,true)==mp3,"MP3 saver");
        check(QualityVariants.choose(Collections.singletonList(flac),true)==flac,"Singleton unchanged");
        var high=t("9","a","El más sucio","Marea","Álbum","song.mp3","MP3",248,11000000);
        check(QualityVariants.choose(Arrays.asList(mp3,high),false)==high,"High bitrate lossy");
        check(QualityVariants.choose(Arrays.asList(mp3,high),true)==mp3,"Low bitrate same format");
        check(QualityVariants.choose(Arrays.asList(flac,ogg),true)==ogg,"No MP3 fallback");
        var blank1=t("a","s","Song","Artist","","Song.flac","FLAC",100,5000000);
        var blank2=t("b","s","Song","Artist","","Song.mp3","MP3",102,1000000);
        var blank3=t("c","s","Song","Artist","","Different.mp3","MP3",101,1000000);
        var blank4=t("d","s","Song","Artist","","Song.mp3","MP3",104,1000000);
        check(QualityVariants.groups(Arrays.asList(blank1,blank2,blank3,blank4)).size()==3,"Missing album and duration chain");
        var explicit=new QualityVariants.Entry("e","s","Song","Artist","Album","Song.flac","FLAC",100,5000000,"recording-a",100000,0);
        var taggedAlias=new QualityVariants.Entry("ea","s","Alternate title","Artist","Album","Song.flac","FLAC",100,5000000,"recording-a",100000,0);
        var lower=t("old1","s","Song","Artist","Album","Song.mp3","MP3",98,1000000);
        var upper=t("old2","s","Alternate title","Artist","Album","Song.mp3","MP3",102,1000000);
        check(QualityVariants.groups(Arrays.asList(explicit,taggedAlias,lower,upper)).size()==3,"Do not attach conflicting legacy groups at both ends of a duration span");
        check(QualityVariants.groups(Arrays.asList(upper,lower,taggedAlias,explicit)).size()==3,"Same result regardless of order");
        check(QualityVariants.groups(Arrays.asList(explicit,taggedAlias,lower)).size()==1,"Multiple textual identities under a single explicit ID");
        check(QualityVariants.groups(Arrays.asList(explicit,blank2)).size()==2,"Missing album must not weaken textual match");
        System.out.println("QualityVariants tests passed");
    }
}
