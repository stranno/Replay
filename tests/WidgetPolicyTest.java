import replay.app.WidgetPolicy;
import static replay.app.WidgetPolicy.Layout.*;
public class WidgetPolicyTest {
    private static void expect(boolean v){if(!v)throw new AssertionError();}
    public static void main(String[] args){
        expect(WidgetPolicy.layout(WidgetPolicy.Kind.MINI,120,120)==WidgetPolicy.Layout.MINI);
        expect(WidgetPolicy.layout(WidgetPolicy.Kind.COMPACT,270,60)==STRIP);
        expect(WidgetPolicy.layout(WidgetPolicy.Kind.PLAYER,270,130)==WidgetPolicy.Layout.PLAYER);
        expect(WidgetPolicy.layout(WidgetPolicy.Kind.PLAYER,270,210)==TALL);
        expect(WidgetPolicy.layout(WidgetPolicy.Kind.QUICK,120,120)==WidgetPolicy.Layout.QUICK);
        expect(WidgetPolicy.layout(WidgetPolicy.Kind.QUEUE,270,220)==WidgetPolicy.Layout.QUEUE);
        expect(WidgetPolicy.queueRows(150)==2);
        expect(WidgetPolicy.queueRows(190)==3);
        expect(WidgetPolicy.queueRows(1000)==5);
        expect(WidgetPolicy.permille(50,100)==500);
        expect(WidgetPolicy.permille(100,0)==0);
        expect(WidgetPolicy.permille(Long.MAX_VALUE,100)==1000);
        expect(WidgetPolicy.permille(-1,100)==0);
        expect(!WidgetPolicy.shouldTick(true,true,14999));
        expect(WidgetPolicy.shouldTick(true,true,15000));
        expect(!WidgetPolicy.shouldTick(true,false,30000));
        expect(!WidgetPolicy.shouldTick(false,true,30000));
        expect(WidgetPolicy.validPreset("continue",0));
        expect(!WidgetPolicy.validPreset("continue",1));
        String group="album/"+"a".repeat(64);
        expect(WidgetPolicy.validPreset(group,123));
        expect(!WidgetPolicy.validPreset(group,0));
        expect(!WidgetPolicy.validPreset("bad/"+"a".repeat(64),123));
        expect(!WidgetPolicy.validPreset("album/a",123));
        expect(WidgetPolicy.accountMatches(0,123));
        expect(!WidgetPolicy.accountMatches(123,456));
        expect(!WidgetPolicy.accountMatches(0,0));
        expect(WidgetPolicy.matchesRow("1/-2/3","1/-2/3",1,2));
        expect(!WidgetPolicy.matchesRow("1/-2/3","1/-2/4",1,2));
        expect(!WidgetPolicy.matchesRow("1/-2/3","1/-2/3",2,2));
    }
}
