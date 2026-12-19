package replay.app;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

@UnstableApi
public final class ReplayAudioProcessor extends BaseAudioProcessor {
    private volatile AudioDsp.Config config=new AudioDsp.Config(AudioDsp.parse(""),0,null,0,true,false);
    private AudioDsp.Config applied;
    private AudioDsp.Engine engine;
    private int channel;
    private volatile long clipped,blocks,nanos;
    private volatile int rate,channels,filters;
    public void setConfig(AudioDsp.Config config){this.config=config;}
    @Override protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat format) throws AudioProcessor.UnhandledAudioFormatException {
        // Media3's default PCM conversion supplies 16 bit samples.
        if(format.encoding!=C.ENCODING_PCM_16BIT)return AudioProcessor.AudioFormat.NOT_SET;
        return format;
    }
    @Override protected void onFlush(){applied=null;engine=null;channel=0;rate=inputAudioFormat.sampleRate;channels=inputAudioFormat.channelCount;}
    @Override protected void onReset(){applied=null;engine=null;rate=0;channels=0;filters=0;}
    @Override public void queueInput(ByteBuffer input){
        // The Media3 pipeline probes processors with its shared EMPTY_BUFFER,
        // including before allocating any output. Never copy that buffer onto itself.
        if(!input.hasRemaining())return;
        int size=input.remaining();
        ByteBuffer output=replaceOutputBuffer(size).order(ByteOrder.nativeOrder());
        AudioDsp.Config c=config;
        if(!c.active()){
            applied=null;engine=null;filters=0;output.put(input);output.flip();return;
        }
        if(applied!=c){
            engine=new AudioDsp.Engine(c,inputAudioFormat.sampleRate,inputAudioFormat.channelCount);
            applied=c;filters=engine.filters();
        }
        long start=System.nanoTime(),before=engine.clipped;
        input.order(ByteOrder.nativeOrder());
        while(input.remaining()>=2){
            output.putShort(engine.sample(input.getShort(),channel));
            if(++channel>=inputAudioFormat.channelCount)channel=0;
        }
        if(input.hasRemaining())output.put(input);
        output.flip();clipped+=engine.clipped-before;blocks++;nanos+=System.nanoTime()-start;
    }
    public String debug(){
        long n=blocks;
        return (config.active()?"ACTIVE":"BYPASS")+" | "+rate+" Hz / "+channels+" ch | filters "+filters+
                " | clipped samples "+clipped+" | "+(n==0?"—":String.format(java.util.Locale.US,"%.3f ms/block",nanos/(n*1000000.0)));
    }
    public void resetStats(){clipped=0;blocks=0;nanos=0;}
}
