import java.io.*;
import java.util.*;

/** 从混淆字体 cmap 提取所有 PUA 码点，写入文件供 FuzzyMatch 使用。 */
public class ExtractPua {
    static byte[] d;
    static int u8(int p){return d[p]&255;}
    static int u16(int p){return (u8(p)<<8)|u8(p+1);}
    static long u32(int p){return ((long)u8(p)<<24)|((long)u8(p+1)<<16)|((long)u8(p+2)<<8)|u8(p+3);}
    public static void main(String[] a)throws Exception{
        ByteArrayOutputStream bo=new ByteArrayOutputStream();
        InputStream in=new FileInputStream(a[0]);byte[] b=new byte[16384];int n;
        while((n=in.read(b))>0)bo.write(b,0,n);in.close();d=bo.toByteArray();
        int num=u16(4),cmap=-1;
        for(int i=0;i<num;i++){int p=12+i*16;String t=new String(d,p,4,"ISO-8859-1");if(t.equals("cmap"))cmap=(int)u32(p+8);}
        int nsub=u16(cmap+2);int best=-1,bestFmt=-1;
        for(int i=0;i<nsub;i++){
            int p=cmap+4+i*8;int plat=u16(p),enc=u16(p+2),sub=(int)u32(p+4);int fmt=u16(cmap+sub);
            if(plat==3&&(enc==1||enc==10)){if(fmt==12||fmt==4){best=cmap+sub;bestFmt=fmt;}}
        }
        TreeSet<Integer> pua=new TreeSet<Integer>();
        if(bestFmt==12){
            int g=(int)u32(best+12);
            for(int i=0;i<g;i++){int p=best+16+i*12;long lo=u32(p),hi=u32(p+4);
                for(long c=lo;c<=hi&&c-lo<200000;c++)if(c>=0xE000&&c<=0xF8FF)pua.add((int)c);}
        } else if(bestFmt==4){
            int sx=u16(best+6),seg=sx/2,eb=best+14,sb=eb+sx+2;
            for(int s=0;s<seg;s++){int end=u16(eb+s*2),start=u16(sb+s*2);
                for(int c=start;c<=end;c++)if(c>=0xE000&&c<=0xF8FF)pua.add(c);}
        }
        PrintWriter pw=new PrintWriter(new OutputStreamWriter(new FileOutputStream(a[1]),"UTF-8"));
        StringBuilder sb=new StringBuilder();
        for(int c:pua){sb.append(String.format("\\u%04X",c));}
        pw.print(sb.toString());pw.close();
        System.out.println("PUA in font cmap: "+pua.size());
    }
}
