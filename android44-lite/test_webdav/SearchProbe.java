import com.pearead.lite.*;
public class SearchProbe {
  public static void main(String[] a) throws Exception {
    Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
    java.lang.reflect.Method m = api.getDeclaredMethod("search", String.class, int.class);
    m.setAccessible(true);
    Object books = m.invoke(null, "天地至圣", 0);
    java.util.List<?> bl=(java.util.List<?>)books;
    System.out.println("books="+bl.size());
    if(!bl.isEmpty()){
      Object b=bl.get(0);
      for(String f:new String[]{"id","title","score","readCount","wordNumber","creationStatus","category"}){
        java.lang.reflect.Field fld=b.getClass().getDeclaredField(f); fld.setAccessible(true);
        System.out.println(f+"="+fld.get(b));
      }
    }
  }
}
