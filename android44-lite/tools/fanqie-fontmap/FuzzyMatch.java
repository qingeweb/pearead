import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.geom.Rectangle2D;
import java.awt.image.*;
import java.io.*;
import java.util.*;

/**
 * 模糊字形匹配：容忍混淆字体的微小变形。
 * 先按 ink 包围盒裁剪归一化到 32x32 二值图，再用 IoU + 位移容差比对。
 */
public class FuzzyMatch {
    static final int SZ=64, N=32;
    static final FontRenderContext FRC=new FontRenderContext(null,false,false);
    static Font load(String p,float s)throws Exception{return Font.createFont(Font.TRUETYPE_FONT,new File(p)).deriveFont(s);}

    /** 渲染并按 ink 包围盒归一化到 NxN 二值图 */
    static boolean[] norm(Font font,int cp){
        BufferedImage img=new BufferedImage(SZ,SZ,BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g=img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        g.setColor(Color.WHITE);g.fillRect(0,0,SZ,SZ);
        g.setColor(Color.BLACK);g.setFont(font);
        String s=new String(Character.toChars(cp));
        Rectangle2D b=font.getStringBounds(s,FRC);
        int x=(int)Math.round((SZ-b.getWidth())/2-b.getX());
        int y=(int)Math.round((SZ-b.getHeight())/2-b.getY());
        g.drawString(s,x,y);g.dispose();
        byte[] px=((DataBufferByte)img.getRaster().getDataBuffer()).getData();
        // ink bbox
        int minX=SZ,minY=SZ,maxX=-1,maxY=-1;
        for(int yy=0;yy<SZ;yy++)for(int xx=0;xx<SZ;xx++){
            int v=px[yy*SZ+xx]&255;
            if(v<128){if(xx<minX)minX=xx;if(xx>maxX)maxX=xx;if(yy<minY)minY=yy;if(yy>maxY)maxY=yy;}
        }
        boolean[] out=new boolean[N*N];
        if(maxX<minX)return out;
        int bw=maxX-minX+1,bh=maxY-minY+1;
        for(int yy=0;yy<N;yy++)for(int xx=0;xx<N;xx++){
            int sx=minX+(int)((xx+0.5)*bw/N), sy=minY+(int)((yy+0.5)*bh/N);
            if(sx>=0&&sx<SZ&&sy>=0&&sy<SZ)out[yy*N+xx]=(px[sy*SZ+sx]&255)<128;
        }
        return out;
    }

    static int[] inkBits(boolean[] a){int n=0;for(boolean b:a)if(b)n++;return new int[]{n};}

    /** IoU of two normalized bitmaps (no shift) */
    static double iou(boolean[] a,boolean[] b){
        int inter=0,uni=0;
        for(int i=0;i<a.length;i++){if(a[i]&&b[i])inter++;if(a[i]||b[i])uni++;}
        return uni==0?0:(double)inter/uni;
    }

    public static void main(String[] args)throws Exception{
        String obfPath=args[0],stdPath=args[1],outPath=args[2],htmlPath=args[3];
        Font obf=load(obfPath,40f),std=load(stdPath,40f);
        System.err.println("fonts: "+obf.getFontName()+" / "+std.getFontName());
        TreeSet<Integer> puaSet=new TreeSet<Integer>();
        String src=readAll(htmlPath);
        // 若输入是反斜杠 u 转义形式（字体 cmap 全量码点），按转义解析；否则从文本直接收集 PUA
        if(src.contains("\\u")){
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\\\u([0-9A-Fa-f]{4})").matcher(src);
            while(m.find())puaSet.add(Integer.parseInt(m.group(1),16));
        }else{
            for(int i=0;i<src.length();){int cp=src.codePointAt(i);if(cp>=0xE000&&cp<=0xF8FF)puaSet.add(cp);i+=Character.charCount(cp);}
        }
        System.err.println("PUA="+puaSet.size());

        // 候选字集：CJK 基本区
        int[] cps=new int[0x9FFF-0x4E00+1];
        for(int c=0x4E00;c<=0x9FFF;c++)cps[c-0x4E00]=c;
        boolean[][] stdBits=new boolean[cps.length][];
        int[] stdInk=new int[cps.length];

        PrintWriter pw=new PrintWriter(new OutputStreamWriter(new FileOutputStream(outPath),"UTF-8"));
        int matched=0,low=0;
        for(int pua:puaSet){
            boolean[] pb=norm(obf,pua);
            int pInk=0;for(boolean b:pb)if(b)pInk++;
            if(pInk<3){continue;}
            int best=-1;double bestScore=-1;double second=-1;
            for(int i=0;i<cps.length;i++){
                if(stdBits[i]==null){stdBits[i]=norm(std,cps[i]);int n=0;for(boolean b:stdBits[i])if(b)n++;stdInk[i]=n;}
                // ink 数量差异过大直接跳过（加速）
                int diff=Math.abs(stdInk[i]-pInk);
                if(diff>Math.max(8,pInk*0.5))continue;
                double s=iou(pb,stdBits[i]);
                if(s>bestScore){second=bestScore;bestScore=s;best=i;}
                else if(s>second)second=s;
            }
            double conf=bestScore-second;
            if(best>=0 && bestScore>=0.30 && conf>=0.02){
                int uni=cps[best];
                pw.printf("%04X\t%04X\t%s\tscore=%.3f conf=%.3f%n",pua,uni,new String(Character.toChars(uni)),bestScore,conf);
                matched++;
            }else low++;
        }
        pw.close();
        System.out.println("MATCHED="+matched+" LOW_CONF="+low);
    }
    static String readAll(String f)throws Exception{
        StringBuilder sb=new StringBuilder();Reader r=new InputStreamReader(new FileInputStream(f),"UTF-8");
        char[] b=new char[8192];int n;while((n=r.read(b))>0)sb.append(b,0,n);r.close();return sb.toString();
    }
}
