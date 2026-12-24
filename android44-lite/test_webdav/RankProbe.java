import com.pearead.lite.*;
public class RankProbe {
  public static void main(String[] a) throws Exception {
    Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
    java.lang.reflect.Method disc = api.getDeclaredMethod("discovery", String.class);
    disc.setAccessible(true);
    Object groups = disc.invoke(null, "bookstore/homepage");
    java.util.List<?> gl = (java.util.List<?>) groups;
    System.out.println("groups="+gl.size());
    int shown=0;
    for (Object g : gl) {
      java.lang.reflect.Field fn = g.getClass().getDeclaredField("name"); fn.setAccessible(true);
      java.lang.reflect.Field fb = g.getClass().getDeclaredField("books"); fb.setAccessible(true);
      String name=(String)fn.get(g);
      java.util.List<?> books=(java.util.List<?>)fb.get(g);
      System.out.println("== "+name+" ("+books.size()+")");
      for (Object b : books) {
        for (String f : new String[]{"title","score","wordNumber","readCount","creationStatus"}) {
          try { java.lang.reflect.Field fld=b.getClass().getDeclaredField(f); fld.setAccessible(true);
            System.out.print("  "+f+"="+fld.get(b)); } catch(Exception e){}
        }
        System.out.println();
        if(++shown>=8) return;
      }
      if(shown>=8) return;
    }
  }
}
