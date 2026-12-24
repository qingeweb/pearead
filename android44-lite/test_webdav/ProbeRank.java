import java.lang.reflect.*;

/** 用正确的官方 path 探测榜单接口（rank/v）。xGorgon 的 path 是 reading/bookapi/rank/v 之后的相对段。 */
public class ProbeRank {
    public static void main(String[] args) throws Exception {
        Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
        Method g = api.getDeclaredMethod("gorgonJson", String.class, String.class);
        g.setAccessible(true);
        String[][] tests = {
            {"rank", "rank_id=rank_recommend&algo_type=101&rank_sub_info_id=0"},
            {"rank", "rank_id=1&algo_type=101&rank_sub_info_id=0"},
            {"rank", "rank_id=rank_peak&algo_type=200&rank_sub_info_id=0"},
            {"homepage", "tab_type=2&offset=0"},
        };
        for (String[] t : tests) {
            try {
                Object root = g.invoke(null, t[0], t[1]);
                java.util.Map<?,?> m = (java.util.Map<?,?>) root;
                System.out.println(t[0]+"?"+t[1]+" -> code="+m.get("code")+" keys="+m.keySet());
                Object d=m.get("data");
                if(d!=null){
                    java.io.FileOutputStream f=new java.io.FileOutputStream("probe_"+t[0]+"_"+t[1].split("&")[0].split("=")[1]+".json");
                    Class<?> crdt=Class.forName("com.pearead.lite.Crdt");
                    Method sj=crdt.getDeclaredMethod("syncJson",Object.class); sj.setAccessible(true);
                    f.write(((String)sj.invoke(null,root)).getBytes("UTF-8")); f.close();
                }
            } catch (Exception e) {
                Throwable c=e.getCause()==null?e:e.getCause();
                String msg=c.getMessage()==null?"":c.getMessage();
                System.out.println(t[0]+"?"+t[1]+" -> ERR "+msg.substring(0,Math.min(90,msg.length())));
            }
        }
    }
}
