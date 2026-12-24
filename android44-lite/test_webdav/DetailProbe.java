import com.pearead.lite.*;
public class DetailProbe {
  public static void main(String[] a) throws Exception {
    // 用反射调用包私有 FanqieApi.detail
    Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
    java.lang.reflect.Method detail = api.getDeclaredMethod("detail", String.class);
    detail.setAccessible(true);
    String[] ids = {"701433835",""};
    String id = a.length>0 ? a[0] : "701433835";
    try {
      Object b = detail.invoke(null, id);
      if (b == null) { System.out.println("detail returned null"); return; }
      for (String f : new String[]{"id","title","author","score","wordNumber","readCount","newChapter","intro"}) {
        try {
          java.lang.reflect.Field fld = b.getClass().getDeclaredField(f);
          fld.setAccessible(true);
          Object v = fld.get(b);
          System.out.println(f+" = "+String.valueOf(v).substring(0, Math.min(80, String.valueOf(v).length())));
        } catch(Exception e) { System.out.println(f+" <err>"); }
      }
      try {
        java.lang.reflect.Field fld = b.getClass().getDeclaredField("creationStatus");
        fld.setAccessible(true);
        System.out.println("creationStatus = "+fld.getInt(b));
      } catch(Exception e) {}
    } catch (java.lang.reflect.InvocationTargetException e) {
      System.out.println("detail threw: "+e.getCause());
    }
  }
}
