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
    // A separating physical fold uses its real position; a horizontal fold falls
    // back to the larger safe region pending a dedicated tabletop experience.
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
