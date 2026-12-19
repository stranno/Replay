package replay.app;

import java.util.*;
import java.util.regex.*;

/** Pure PCM math, independent of Android; profiles use Equalizer APO syntax. */
public final class AudioDsp {
    private AudioDsp() {}
    public static final int MAX_FILTERS=15;
    public static final class Gain {
        public final Double track,album,trackPeak,albumPeak;
        public Gain(Double track,Double album,Double trackPeak,Double albumPeak){
            this.track=track;this.album=album;this.trackPeak=trackPeak;this.albumPeak=albumPeak;
        }
        public boolean present(){return track!=null||album!=null||trackPeak!=null||albumPeak!=null;}
    }
    public static final class GainTags {
        private Double track,album,trackPeak,albumPeak;
        public void add(String key,String value){
            String k=key.trim().toUpperCase(Locale.ROOT);
            if(!k.startsWith("REPLAYGAIN_"))return;
            boolean peak=k.endsWith("_PEAK");
            Double d=parseNumber(value,peak);
            if(d==null)return;
            switch(k){
                case "REPLAYGAIN_TRACK_GAIN": track=d;break;
                case "REPLAYGAIN_ALBUM_GAIN": album=d;break;
                case "REPLAYGAIN_TRACK_PEAK": trackPeak=d;break;
                case "REPLAYGAIN_ALBUM_PEAK": albumPeak=d;break;
            }
        }
        public Gain result(){return new Gain(track,album,trackPeak,albumPeak);}
    }
    private static Double parseNumber(String s,boolean peak){
        try {
            String v=s.trim();
            if(!peak&&v.toLowerCase(Locale.ROOT).endsWith("db"))v=v.substring(0,v.length()-2).trim();
            double d=Double.parseDouble(v);
            return Double.isFinite(d)&&(peak?d>0&&d<=64:d>=-60&&d<=40)?d:null;
        }catch(Exception e){return null;}
    }
    public static final class Band {
        public final String type; public final double hz,db,q;
        Band(String type,double hz,double db,double q){
            if(!Arrays.asList("PK","LS","HS","LP","HP").contains(type)||!Double.isFinite(hz)||!Double.isFinite(db)||!Double.isFinite(q)
                ||hz<10||hz>48000||db<-24||db>24||q<0.1||q>20)throw new IllegalArgumentException("Invalid filter");
            this.type=type;this.hz=hz;this.db=db;this.q=q;
        }
    }
    public static final class Profile {
        public final double preamp;public final List<Band> bands;
        Profile(double preamp,List<Band> bands){
            if(!Double.isFinite(preamp)||preamp<-40||preamp>24||bands.size()>MAX_FILTERS)throw new IllegalArgumentException("Invalid profile");
            this.preamp=preamp;this.bands=Collections.unmodifiableList(new ArrayList<>(bands));
        }
    }
    private static final String NUM="([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))";
    private static final Pattern PRE=Pattern.compile("(?i)^Preamp:\\s*"+NUM+"\\s*dB\\s*$");
    private static final Pattern FILTER=Pattern.compile("(?i)^Filter(?:\\s+\\d+)?:\\s*(ON|OFF)\\s+(PK|LS|HS|LP|HP|LSC|HSC)\\s+Fc\\s+"+NUM+"\\s*Hz(?:\\s+Gain\\s+"+NUM+"\\s*dB)?(?:\\s+Q\\s+"+NUM+")?\\s*$");
    public static Profile parse(String input){
        if(input.length()>16384)throw new IllegalArgumentException("Profile too large");
        double preamp=0;List<Band> bands=new ArrayList<>();
        for(String raw:input.split("\\r?\\n")){
            String line=raw.trim();
            if(line.isEmpty()||line.startsWith("#")||line.startsWith(";"))continue;
            Matcher p=PRE.matcher(line),f=FILTER.matcher(line);
            if(p.matches()){preamp=Double.parseDouble(p.group(1));continue;}
            if(!f.matches())throw new IllegalArgumentException("Unsupported EQ line: "+line.substring(0,Math.min(100,line.length())));
            if(f.group(1).equalsIgnoreCase("OFF"))continue;
            String type=f.group(2).toUpperCase(Locale.ROOT);
            if(type.equals("LSC"))type="LS";if(type.equals("HSC"))type="HS";
            double hz=Double.parseDouble(f.group(3));
            double gain=f.group(4)==null?0:Double.parseDouble(f.group(4));
            double q=f.group(5)==null?0.70710678:Double.parseDouble(f.group(5));
            bands.add(new Band(type,hz,gain,q));
            if(bands.size()>MAX_FILTERS)throw new IllegalArgumentException("Maximum 15 active filters");
        }
        return new Profile(preamp,bands);
    }
    public static double selectedGain(Gain g,int mode,boolean albumContext){
        if(g==null||mode==0)return 0;
        Double d=(mode==2||(mode==3&&albumContext))?g.album:g.track;
        if(d==null)d=(mode==2||(mode==3&&albumContext))?g.track:g.album;
        return d==null?0:d;
    }
    public static Double selectedPeak(Gain g,int mode,boolean albumContext){
        if(g==null||mode==0)return null;
        boolean album=mode==2||(mode==3&&albumContext);
        return album?(g.album!=null?g.albumPeak:g.trackPeak):(g.track!=null?g.trackPeak:g.albumPeak);
    }
    public static final class Config {
        public final Profile profile;public final double gain,balance;public final boolean protect,compress;
        public Config(Profile profile,double gain,Double peak,double balance,boolean protect,boolean compress){
            this.profile=profile;this.protect=protect;this.compress=compress;this.balance=Math.max(-1,Math.min(1,balance));
            // Conservative headroom: sum positive filter gains, and use the measured
            // peak when available. Output clipping protection remains a final safeguard.
            double db=profile.preamp+gain;
            if(protect){
                double boost=0;for(Band b:profile.bands)boost+=Math.max(0,b.db);
                double pk=peak==null?1:peak;
                db=Math.min(db,-20*Math.log10(pk)-boost);
            }
            this.gain=Math.pow(10,db/20);
        }
        public boolean active(){return gain!=1||balance!=0||compress||!profile.bands.isEmpty();}
    }
    // RBJ biquad coefficients, direct form II transposed.
    private static final class Biquad {
        final double b0,b1,b2,a1,a2;
        private final double[] z1,z2;
        Biquad(Band b,int rate,int channels){
            double w=2*Math.PI*b.hz/rate,cs=Math.cos(w),sn=Math.sin(w),a=sn/(2*b.q),A=Math.pow(10,b.db/40);
            double aa0=1,aa1=0,aa2=0,bb0=1,bb1=0,bb2=0;
            switch(b.type){
                case "PK": bb0=1+a*A;bb1=-2*cs;bb2=1-a*A;aa0=1+a/A;aa1=-2*cs;aa2=1-a/A;break;
                case "LP":bb0=(1-cs)/2;bb1=1-cs;bb2=bb0;aa0=1+a;aa1=-2*cs;aa2=1-a;break;
                case "HP":bb0=(1+cs)/2;bb1=-(1+cs);bb2=bb0;aa0=1+a;aa1=-2*cs;aa2=1-a;break;
                case "LS": {
                    double beta=2*Math.sqrt(A)*a;
                    bb0=A*((A+1)-(A-1)*cs+beta);bb1=2*A*((A-1)-(A+1)*cs);bb2=A*((A+1)-(A-1)*cs-beta);
                    aa0=(A+1)+(A-1)*cs+beta;aa1=-2*((A-1)+(A+1)*cs);aa2=(A+1)+(A-1)*cs-beta;break;
                }
                case "HS": {
                    double beta=2*Math.sqrt(A)*a;
                    bb0=A*((A+1)+(A-1)*cs+beta);bb1=-2*A*((A-1)+(A+1)*cs);bb2=A*((A+1)+(A-1)*cs-beta);
                    aa0=(A+1)-(A-1)*cs+beta;aa1=2*((A-1)-(A+1)*cs);aa2=(A+1)-(A-1)*cs-beta;break;
                }
            }
            b0=bb0/aa0;b1=bb1/aa0;b2=bb2/aa0;a1=aa1/aa0;a2=aa2/aa0;
            z1=new double[channels];z2=new double[channels];
        }
        double process(double x,int ch){
            double y=b0*x+z1[ch];z1[ch]=b1*x-a1*y+z2[ch];z2[ch]=b2*x-a2*y;return y;
        }
    }
    public static final class Engine {
        private final Config config;private final Biquad[] filters;private final double[] envelopes;
        private final int channels;
        private final double attack,release;
        public long clipped;
        public Engine(Config config,int rate,int channels){
            this.config=config;this.channels=channels;envelopes=new double[channels];
            List<Biquad> valid=new ArrayList<>();
            for(Band b:config.profile.bands)if(b.hz<rate*0.49)valid.add(new Biquad(b,rate,channels));
            filters=valid.toArray(new Biquad[0]);attack=Math.exp(-1.0/(rate*0.01));release=Math.exp(-1.0/(rate*0.15));
        }
        public short sample(short sample,int ch){
            double x=sample/32768.0*config.gain;
            for(Biquad f:filters)x=f.process(x,ch);
            if(config.compress){
                double magnitude=Math.abs(x),e=envelopes[ch],k=magnitude>e?attack:release;
                e=k*e+(1-k)*magnitude;envelopes[ch]=e;
                if(e>0.125)x*=Math.sqrt(0.125/e);
            }
            if(channels==2)x*=ch==0?1-Math.max(0,config.balance):1+Math.min(0,config.balance);
            if(!Double.isFinite(x)){clipped++;return 0;}
            double pcm=x*32768.0;
            if(pcm>32767||pcm<-32768)clipped++;
            return (short)Math.round(Math.max(-32768,Math.min(32767,pcm)));
        }
        public int filters(){return filters.length;}
    }
}
