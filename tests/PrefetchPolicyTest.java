package replay.app;

import static replay.app.PrefetchPolicy.Gate.*;

public class PrefetchPolicyTest {
    private static int cases;
    private static void expect(PrefetchPolicy.Gate expected,boolean enabled,boolean track,
                               boolean ready,boolean playing,boolean advanced,boolean active,
                               long buffered,long remaining) {
        PrefetchPolicy.Gate actual=PrefetchPolicy.decide(enabled,track,ready,playing,advanced,active,buffered,remaining);
        if(actual!=expected)throw new AssertionError("Expected "+expected+" got "+actual+" ("+buffered+" ms)");
        cases++;
    }
    public static void main(String[] args) {
        expect(DISABLED,false,true,true,true,true,false,60000,100000);
        expect(IDLE,true,false,false,false,false,false,0,-1);
        expect(BUFFERING,true,true,false,true,true,true,60000,100000);
        expect(PAUSED,true,true,true,false,true,true,60000,100000);
        expect(STARTING,true,true,true,true,false,false,60000,100000);
        expect(STARTING,true,true,true,true,false,true,60000,100000);
        expect(BUILDING_BUFFER,true,true,true,true,true,false,14999,100000);
        expect(RUNNING,true,true,true,true,true,false,15000,100000);
        expect(RUNNING,true,true,true,true,true,true,7500,100000);
        expect(LOW_BUFFER,true,true,true,true,true,true,7499,100000);
        expect(BUILDING_BUFFER,true,true,true,true,true,false,9000,100000);
        expect(RUNNING,true,true,true,true,true,false,15000,-1);
        expect(BUILDING_BUFFER,true,true,true,true,true,false,4000,-1);
        expect(RUNNING,true,true,true,true,true,false,4000,4000);
        expect(RUNNING,true,true,true,true,true,false,4000,4250);
        expect(BUILDING_BUFFER,true,true,true,true,true,false,4000,4251);
        expect(STARTING,true,true,true,true,false,false,4000,4000);
        System.out.println(cases+" prefetch policy checks passed");
    }
}
