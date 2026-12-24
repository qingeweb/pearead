import java.lang.reflect.*;
public class ProbeSearch {
  public static void main(String[] a) throws Exception {
    Class<?> api=Class.forName("com.pearead.lite.FanqieApi");
    Method g=api.getDeclaredMethod("gorgonJson",String.class,String.class); g.setAccessible(true);
    for(int off: new int[]{0,10,20}){
      Object root=g.invoke(null,"search/search","q="+java.net.URLEncoder.encode("都市","UTF-8")+"&offset="+off+"&search_id=");
      java.util.Map<?,?> m=(java.util.Map<?,?>)root;
      Object d=m.get("data"); java.util.Map<?,?> dm=(java.util.Map<?,?>)d;
      Object rows=dm.get("search_result");
      System.out.println("offset="+off+" code="+m.get("code")+" n="+(rows instanceof java.util.List?((java.util.List)rows).size():-1));
    }
  }
}
