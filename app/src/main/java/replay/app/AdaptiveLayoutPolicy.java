package replay.app;

/** Coordinates are local to the usable content, in dp. No model-specific heuristics. */
public final class AdaptiveLayoutPolicy {
    private AdaptiveLayoutPolicy() {}
    public static final int MIN_PANE = 300, MIN_HEIGHT = 340, DIVIDER = 1;
    public static final class Layout {
        public final int x, y, width, height, left, gap, right;
        Layout(int x,int y,int width,int height,int left,int gap,int right) {
            this.x=x;this.y=y;this.width=width;this.height=height;this.left=left;this.gap=gap;this.right=right;
        }
        public boolean split(){return left>0&&right>0;}
        public boolean rail(){return width>=800&&height>=400&&!split();}
    }
    /** The two unobstructed regions of a reported horizontal separating fold. */
    public static final class Tabletop {
        public final int width, top, gap, bottom;
        Tabletop(int width,int top,int gap,int bottom){
            this.width=width;this.top=top;this.gap=gap;this.bottom=bottom;
        }
    }
    /** Auxiliary browsing is optional when controls already use the lower region. */
    public enum LowerPanel { CONTROLS, STACKED, SIDE_BY_SIDE }
    public static LowerPanel lowerPanel(int width,int height) {
        if(width>=MIN_PANE&&height>=300)return LowerPanel.STACKED;
        if(width>=680&&height>=230)return LowerPanel.SIDE_BY_SIDE;
        return LowerPanel.CONTROLS;
    }
    public static Tabletop tabletop(int w,int h,boolean horizontal,int start,int end,boolean playerVisible){
        if(!horizontal||!playerVisible||w<MIN_PANE||h<=0)return null;
        start=Math.max(0,Math.min(start,h));end=Math.max(start,Math.min(end,h));
        // A very small panel would hide the artwork/lyrics or the transport.
        if(start<140||h-end<180)return null;
        return new Tabletop(w,start,end-start,h-end);
    }
    // A separating physical fold uses its real position. When tabletop is not
    // requested or the two regions cannot fit, use the larger safe region.
    public static Layout assess(int w,int h,boolean vertical,boolean horizontal,int start,int end,boolean wantSplit){
        w=Math.max(w,0);h=Math.max(h,0);
        if(vertical||horizontal){
            int limit=vertical?w:h;
            start=Math.max(0,Math.min(start,limit));end=Math.max(start,Math.min(end,limit));
            int a=start,b=limit-end;
            if(vertical&&wantSplit&&a>=MIN_PANE&&b>=MIN_PANE&&h>=MIN_HEIGHT){
                return new Layout(0,0,w,h,a,end-start,b);
            }
            if(a>=b)return new Layout(0,0,vertical?a:w,vertical?h:a,0,0,0);
            return new Layout(vertical?end:0,horizontal?end:0,vertical?b:w,vertical?h:b,0,0,0);
        }
        if(wantSplit&&w>=MIN_PANE*2+DIVIDER&&h>=MIN_HEIGHT){
            int left=(w-DIVIDER)/2;
            return new Layout(0,0,w,h,left,DIVIDER,w-left-DIVIDER);
        }
        return new Layout(0,0,w,h,0,0,0);
    }
}
