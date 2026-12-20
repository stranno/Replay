package replay.app;

public final class AdaptiveLayoutPolicyTest {
    private static void require(boolean value,String label){if(!value)throw new AssertionError(label);}
    public static void main(String[] args){
        var phone=AdaptiveLayoutPolicy.assess(390,800,false,false,0,0,true);
        require(!phone.split()&&!phone.rail()&&phone.width==390,"compact phone");
        var inner=AdaptiveLayoutPolicy.assess(680,720,false,false,0,0,true);
        require(inner.split()&&inner.left>=300&&inner.right>=300&&inner.left+inner.gap+inner.right==680,"medium unfolded");
        var grid=AdaptiveLayoutPolicy.assess(680,720,false,false,0,0,false);
        require(!grid.split()&&grid.width==680,"full-width library or expanded lyrics");
        var tablet=AdaptiveLayoutPolicy.assess(980,670,false,false,0,0,false);
        require(tablet.rail()&&!tablet.split(),"tablet navigation rail");
        require(!AdaptiveLayoutPolicy.assess(680,300,false,false,0,0,true).split(),"short landscape");
        var hinge=AdaptiveLayoutPolicy.assess(760,720,true,false,355,377,true);
        require(hinge.split()&&hinge.left==355&&hinge.gap==22&&hinge.right==383,"physical vertical hinge");
        var large=AdaptiveLayoutPolicy.assess(760,720,true,false,355,377,false);
        require(!large.split()&&large.x==377&&large.width==383,"fullscreen protects hinge");
        var narrow=AdaptiveLayoutPolicy.assess(550,720,true,false,245,275,true);
        require(!narrow.split()&&narrow.x==275&&narrow.width==275,"narrow hinge fallback");
        var tabletop=AdaptiveLayoutPolicy.assess(750,780,false,true,300,330,true);
        require(!tabletop.split()&&tabletop.y==330&&tabletop.height==450,"horizontal safe region");
        var zero=AdaptiveLayoutPolicy.assess(680,700,true,false,340,340,true);
        require(zero.split()&&zero.gap==0&&zero.left==340,"zero-width separating crease");
        for(int w=300;w<=1000;w++){
            var layout=AdaptiveLayoutPolicy.assess(w,700,false,false,0,0,true);
            require(layout.width==w,"width conserved");
            if(layout.split())require(layout.left+layout.gap+layout.right==w&&layout.left>=300&&layout.right>=300,"valid split");
        }
        System.out.println("Adaptive layout policy OK");
    }
}
