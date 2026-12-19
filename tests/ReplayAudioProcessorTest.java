package replay.app;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class ReplayAudioProcessorTest {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void setup(ReplayAudioProcessor p,int hz) throws Exception {
        var fmt=new AudioProcessor.AudioFormat(hz,2,C.ENCODING_PCM_16BIT);
        check(p.configure(fmt)==fmt,"PCM format retained");
        p.flush();
    }
    private static void empty(ReplayAudioProcessor p){
        p.queueInput(AudioProcessor.EMPTY_BUFFER);
        check(!p.getOutput().hasRemaining(),"Empty probe must produce no data");
    }
    private static void samples(ReplayAudioProcessor p,short a,short b,short expectedA,short expectedB){
        var input=ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        input.putShort(a).putShort(b).flip();
        p.queueInput(input);
        check(!input.hasRemaining(),"PCM consumed");
        var out=p.getOutput();
        check(out.remaining()==4,"PCM size preserved");
        check(Math.abs(out.getShort()-expectedA)<=1&&Math.abs(out.getShort()-expectedB)<=1,"PCM sample values");
        empty(p);
    }
    public static void main(String[] args) throws Exception {
        var p=new ReplayAudioProcessor();
        setup(p,44100);
        empty(p); // exact startup probe: input and unused output share EMPTY_BUFFER
        empty(p);
        samples(p,(short)12000,(short)-8000,(short)12000,(short)-8000);
        p.reset();setup(p,96000);
        p.setConfig(new AudioDsp.Config(AudioDsp.parse(""),-6.02,1.0,0,true,false));
        empty(p);
        samples(p,(short)12000,(short)-8000,(short)6000,(short)-4000);
        p.flush();empty(p);
        samples(p,(short)2000,(short)-2000,(short)1000,(short)-1000);
        System.out.println("Replay PCM startup, bypass, gain and reset tests passed");
    }
}
