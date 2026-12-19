package replay.app;
public final class AudioDspTest {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void near(double a,double b,double e,String message){check(Math.abs(a-b)<e,message+" ("+a+" vs "+b+")");}
    private static double rms(AudioDsp.Config c,int hz){
        int rate=48000;
        AudioDsp.Engine e=new AudioDsp.Engine(c,rate,2);
        double sum=0;int n=0;
        for(int i=0;i<24000;i++){
            short x=(short)(3000*Math.sin(2*Math.PI*hz*i/rate));
            double y=e.sample(x,0);
            check(e.sample((short)0,1)==0,"Independent channel states");
            if(i>=12000){sum+=y*y;n++;}
        }
        check(e.clipped==0,"No clipping in low-amplitude test");
        return Math.sqrt(sum/n);
    }
    public static void main(String[] args){
        var tags=new AudioDsp.GainTags();
        tags.add("replaygain_track_gain","-6.02 dB");tags.add("REPLAYGAIN_ALBUM_GAIN","-3 dB");
        tags.add("REPLAYGAIN_TRACK_PEAK","0.99");tags.add("REPLAYGAIN_ALBUM_PEAK","1.1");
        tags.add("REPLAYGAIN_TRACK_GAIN","NaN");
        var g=tags.result();
        near(AudioDsp.selectedGain(g,1,false),-6.02,0.001,"Track gain");
        near(AudioDsp.selectedGain(g,2,false),-3,0.001,"Album gain");
        near(AudioDsp.selectedGain(g,3,true),-3,0.001,"Album auto");
        near(AudioDsp.selectedPeak(g,3,false),0.99,0.001,"Track peak");
        var flat=AudioDsp.parse("");
        var off=new AudioDsp.Config(flat,0,null,0,true,false);
        check(!off.active(),"Identity DSP");
        var tone=AudioDsp.parse("Preamp: 0 dB\nFilter 1: ON PK Fc 1000 Hz Gain 6 dB Q 1.0\nFilter 2: OFF HS Fc 5000 Hz Gain 4 dB Q 0.7");
        check(tone.bands.size()==1,"OFF ignored");
        var boost=new AudioDsp.Config(tone,0,null,0,false,false);
        near(rms(boost,1000)/rms(off,1000),Math.pow(10,6/20.0),0.01,"Peaking EQ center gain");
        check(rms(boost,50)/rms(off,50)<1.02,"Out of band near unity");
        var protectedConfig=new AudioDsp.Config(tone,0,1.0,0,true,false);
        near(rms(protectedConfig,1000)/rms(off,1000),1,0.01,"Conservative clipping headroom");
        var rg=new AudioDsp.Engine(new AudioDsp.Config(flat,-6.02,0.99,0,true,false),96000,2);
        check(Math.abs(rg.sample((short)10000,0)-5000)<2,"ReplayGain on PCM");
        var balance=new AudioDsp.Engine(new AudioDsp.Config(flat,0,null,1,true,false),44100,2);
        check(balance.sample((short)1234,0)==0&&balance.sample((short)1234,1)==1234,"Balance");
        var shelves=AudioDsp.parse("Filter 1: ON LS Fc 100 Hz Gain 6 dB Q .707\nFilter 2: ON HS Fc 8000 Hz Gain -3 dB Q 0.7");
        check(rms(new AudioDsp.Config(shelves,0,null,0,false,false),40)>rms(off,40)*1.5,"Low shelf");
        var unsupported=AudioDsp.parse("Filter 1: ON PK Fc 40000 Hz Gain 6 dB Q 1");
        check(new AudioDsp.Engine(new AudioDsp.Config(unsupported,0,null,0,false,false),44100,2).filters()==0,"No filter above Nyquist");
        for(String invalid:new String[]{"Filter 1: ON PK Fc 0 Hz Gain 6 dB Q 1","Preamp: 200 dB","garbage","Filter 1: ON PK Fc 100 Hz Gain 0 dB Q 0"}){
            boolean rejected=false;try{AudioDsp.parse(invalid);}catch(IllegalArgumentException ex){rejected=true;}check(rejected,"Reject invalid profile: "+invalid);
        }
        var loud=new AudioDsp.Engine(new AudioDsp.Config(flat,12,null,0,false,false),48000,1);
        check(loud.sample((short)30000,0)==32767&&loud.clipped==1,"Count and clamp clipped samples");
        System.out.println("Audio DSP and profile checks passed");
    }
}
