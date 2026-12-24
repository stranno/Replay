import replay.app.CarPolicy;

public final class CarPolicyTest {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        String key="123456/-1002054978403/19398656";
        String id=CarPolicy.playId("album/aa09",key);
        CarPolicy.Selection s=CarPolicy.selection(id);
        check(s!=null&&s.key.equals(key)&&s.group.equals("album/aa09"));
        check(CarPolicy.selection(key)==null);
        check(CarPolicy.selection("car|album/aa09|../../important")==null);
        check(CarPolicy.selection("car|album/aa09|"+key+"|extra")==null);
        check(CarPolicy.selection("car|../album|"+key)==null);
        check(!CarPolicy.validKey("0/-100/12"));
        check(!CarPolicy.validKey("1/-100/0"));
        check(CarPolicy.validKey("1/100/123"));
        for(int count:new int[]{1,50,500,501,10000,Integer.MAX_VALUE}){
            for(int index:new int[]{0,count/2,count-1}){
                int start=CarPolicy.queueStart(count,index);
                long end=Math.min((long)start+CarPolicy.MAX_QUEUE,count);
                check(start>=0&&start<=index&&index<end&&end-start<=500);
                if(count<=500)check(start==0);
                if(index==count-1&&count>500)check(start==count-500);
            }
        }
        check(CarPolicy.normalize("  Antártida – NACH  ").equals("antartida nach"));
        check(CarPolicy.score("antartida","Antártida","Nach","Almanauta","")>
            CarPolicy.score("antartida","Antártida Remix","Nach","Almanauta",""));
        check(CarPolicy.score("nach almanauta","Antártida","Nach","Almanauta","")>=0);
        check(CarPolicy.score("nach desconocido","Antártida","Nach","Almanauta","")==-1);
        check(CarPolicy.score("beat saber","Balearic Pumping","Jaroslav Beck","Beat Saber","")>0);
        check(CarPolicy.resume(4999,9000)==0);
        check(CarPolicy.resume(120000,240)==120000);
        check(CarPolicy.resume(239000,240)==0);
        check(CarPolicy.resume(604800001,0)==0);
        check(CarPolicy.seek(10000,240000,-15)==0);
        check(CarPolicy.seek(235000,240000,30)==240000);
        check(CarPolicy.seek(90000,240000,30)==120000);
        System.out.println("Car contextual IDs, bounded queue, accent-insensitive search, seek and resume passed");
    }
}
