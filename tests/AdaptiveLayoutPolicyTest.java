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
        var desk=AdaptiveLayoutPolicy.tabletop(750,780,true,300,330,true);
        require(desk!=null&&desk.width==750&&desk.top==300&&desk.gap==30&&desk.bottom==450,"two usable horizontal regions");
        require(desk.top+desk.gap+desk.bottom==780,"no content in physical hinge");
        var crease=AdaptiveLayoutPolicy.tabletop(730,620,true,310,310,true);
        require(crease!=null&&crease.top==310&&crease.bottom==310&&crease.gap==0,"tabletop zero-width crease");
        require(AdaptiveLayoutPolicy.tabletop(730,620,false,310,310,true)==null,"not horizontal");
        require(AdaptiveLayoutPolicy.tabletop(730,620,true,310,310,false)==null,"library or queue not tabletop");
        require(AdaptiveLayoutPolicy.tabletop(730,620,true,100,150,true)==null,"top too short");
        require(AdaptiveLayoutPolicy.tabletop(730,620,true,500,500,true)==null,"bottom too short");
        require(AdaptiveLayoutPolicy.tabletop(280,620,true,310,310,true)==null,"window too narrow");
        require(AdaptiveLayoutPolicy.tabletop(730,620,true,-40,200,true)==null,"out-of-window fold");
        for(int h=320;h<=900;h++){
            var split=AdaptiveLayoutPolicy.tabletop(700,h,true,h/2-5,h/2+5,true);
            if(split!=null)require(split.top>=140&&split.bottom>=180&&split.top+split.gap+split.bottom==h,"tabletop safe bounds");
        }
        require(AdaptiveLayoutPolicy.lowerPanel(730,310)==AdaptiveLayoutPolicy.LowerPanel.STACKED,"room below transport");
        require(AdaptiveLayoutPolicy.lowerPanel(730,299)==AdaptiveLayoutPolicy.LowerPanel.SIDE_BY_SIDE,"short wide panel");
        require(AdaptiveLayoutPolicy.lowerPanel(680,230)==AdaptiveLayoutPolicy.LowerPanel.SIDE_BY_SIDE,"side by side minimum");
        require(AdaptiveLayoutPolicy.lowerPanel(679,230)==AdaptiveLayoutPolicy.LowerPanel.CONTROLS,"not enough width");
        require(AdaptiveLayoutPolicy.lowerPanel(730,229)==AdaptiveLayoutPolicy.LowerPanel.CONTROLS,"not enough height");
        require(AdaptiveLayoutPolicy.lowerPanel(320,300)==AdaptiveLayoutPolicy.LowerPanel.STACKED,"narrow but tall");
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
