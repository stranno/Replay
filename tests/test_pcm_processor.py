"""Exercise the real ReplayAudioProcessor against a minimal Media3 1.6.1 lifecycle fixture.

This host test models the shared zero-length buffer and reusable output semantics,
not the Android AudioTrack implementation or real device playback.
"""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java/replay/app"
FIXTURE = {
    "androidx/media3/common/C.java": """package androidx.media3.common;
public final class C { public static final int ENCODING_PCM_16BIT = 2; }
""",
    "androidx/media3/common/util/UnstableApi.java": """package androidx.media3.common.util;
public @interface UnstableApi {}
""",
    "androidx/media3/common/audio/AudioProcessor.java": """package androidx.media3.common.audio;
import java.nio.*;
public interface AudioProcessor {
    ByteBuffer EMPTY_BUFFER = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());
    final class AudioFormat {
        public static final AudioFormat NOT_SET = new AudioFormat(-1,-1,-1);
        public final int sampleRate, channelCount, encoding;
        public AudioFormat(int rate,int channels,int encoding) {
            this.sampleRate=rate;this.channelCount=channels;this.encoding=encoding;
        }
    }
    class UnhandledAudioFormatException extends Exception {}
    void queueInput(ByteBuffer input);
}
""",
    "androidx/media3/common/audio/BaseAudioProcessor.java": """package androidx.media3.common.audio;
import java.nio.*;
public abstract class BaseAudioProcessor implements AudioProcessor {
    protected AudioFormat inputAudioFormat=AudioFormat.NOT_SET;
    private AudioFormat pending=AudioFormat.NOT_SET;
    private ByteBuffer buffer=EMPTY_BUFFER, output=EMPTY_BUFFER;
    public final AudioFormat configure(AudioFormat f) throws UnhandledAudioFormatException {
        pending=f; return onConfigure(f);
    }
    protected abstract AudioFormat onConfigure(AudioFormat f) throws UnhandledAudioFormatException;
    public final void flush(){ inputAudioFormat=pending;output=EMPTY_BUFFER;onFlush(); }
    public final void reset(){ flush();buffer=EMPTY_BUFFER;pending=inputAudioFormat=AudioFormat.NOT_SET;onReset(); }
    protected void onFlush(){}
    protected void onReset(){}
    protected final ByteBuffer replaceOutputBuffer(int bytes){
        if(buffer.capacity()<bytes) buffer=ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        else buffer.clear();
        return output=buffer;
    }
    public final ByteBuffer getOutput(){ByteBuffer result=output;output=EMPTY_BUFFER;return result;}
}
""",
}

class PcmProcessorTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"), "Java runtime required")
    def test_pcm_buffer_lifecycle(self):
        compiler = ["javac"] if shutil.which("javac") else ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
        if not shutil.which("javac") and "jdk.compiler@" not in subprocess.check_output(["java", "--list-modules"], text=True):
            self.skipTest("JDK compiler module required")
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            sources = []
            for path, body in FIXTURE.items():
                file = root / path
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text(body, encoding="utf-8")
                sources.append(str(file))
            subprocess.run(compiler+["-d", tmp]+sources+[
                str(SRC/"AudioDsp.java"), str(SRC/"ReplayAudioProcessor.java"),
                str(ROOT/"tests/ReplayAudioProcessorTest.java")], check=True)
            subprocess.run(["java", "-cp", tmp, "replay.app.ReplayAudioProcessorTest"], check=True)
