package replay.app;
import java.util.*;
public final class SmartShuffleTest {
    public static void main(String[] args){
        var rows=List.of(new SmartShuffle.Entry("a","One",0),new SmartShuffle.Entry("b","One",0),new SmartShuffle.Entry("c","Two",0),new SmartShuffle.Entry("d","Three",0),new SmartShuffle.Entry("e","Two",0));
        var order=SmartShuffle.order(rows,"a",new Random(17),999999999L);
        if(order.size()!=rows.size()||new HashSet<>(order).size()!=rows.size()||!order.get(0).equals("a")||order.get(1).equals("b"))throw new AssertionError(order);
        var recent=List.of(new SmartShuffle.Entry("old","A",0),new SmartShuffle.Entry("new","B",999999999L));
        if(!SmartShuffle.order(recent,"",new Random(1),999999999L).get(0).equals("old"))throw new AssertionError("Recent track preference");
    }
}
