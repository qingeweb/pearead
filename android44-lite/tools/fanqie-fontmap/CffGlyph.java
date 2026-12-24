import java.io.*;
import java.util.*;

/**
 * 解析 CFF/OTF 字体，提取每个 glyph 的 Type2 charstring "轮廓指纹"。
 * 番茄混淆字体与标准思源黑体同源，同一汉字的 charstring 字节完全一致，
 * 因此可用 charstring 内容的哈希做字形匹配，还原 PUA->Unicode。
 */
public class CffGlyph {
    static byte[] d;
    static int u8(int p){return d[p]&255;}
    static int u16(int p){return (u8(p)<<8)|u8(p+1);}
    static long u32(int p){return ((long)u8(p)<<24)|((long)u8(p+1)<<16)|((long)u8(p+2)<<8)|u8(p+3);}

    static class Font {
        int cmap, cff;
        int[] charStrings;      // INDEX: {dataStart,dataEnd,next}
        int[] topOps;           // parsed Top DICT numbers
        Map<Integer,Integer> unicodeToGid = new HashMap<Integer,Integer>(); // for cmap
        int[] charsetCid;       // gid -> CID/SID
        byte[][] csBytes;       // gid -> charstring bytes
    }

    static byte[] readAll(String f)throws Exception{
        ByteArrayOutputStream bo=new ByteArrayOutputStream();
        InputStream in=new FileInputStream(f);byte[] b=new byte[16384];int n;
        while((n=in.read(b))>0)bo.write(b,0,n);in.close();return bo.toByteArray();
    }

    static Font parse(String path)throws Exception{
        d=readAll(path);
        Font F=new Font();
        int num=u16(4);
        for(int i=0;i<num;i++){
            int p=12+i*16;String t=new String(d,p,4,"ISO-8859-1");int o=(int)u32(p+8);
            if(t.equals("cmap"))F.cmap=o;
            if(t.equals("CFF "))F.cff=o;
        }
        // ---- Top DICT ----
        int hs=u8(F.cff+2),p=F.cff+hs;
        int[] ni=idx(p);p=ni[2];
        int[] ti=idx(p);
        List<Long> nums=new ArrayList<Long>();Map<Integer,Long> ops=new HashMap<Integer,Long>();
        int q=0;
        while(q<ti[1]-ti[0]){
            int pos=ti[0]+q;int b=u8(pos);
            if(b==12){ops.put(1200+u8(pos+1),nums.isEmpty()?0:nums.get(nums.size()-1));nums.clear();q+=2;}
            else if(b<=21){if(!nums.isEmpty())ops.put(b,nums.get(nums.size()-1));nums.clear();q++;}
            else if(b>=32&&b<=246){nums.add((long)(b-139));q++;}
            else if(b>=247&&b<=250){nums.add((long)(b-247)*256+u8(pos+1)+108);q+=2;}
            else if(b>=251&&b<=254){nums.add(-(long)(b-251)*256-u8(pos+1)-108);q+=2;}
            else if(b==28){nums.add((long)(short)u16(pos+1));q+=3;}
            else if(b==29){nums.add(u32(pos+1));q+=5;}
            else if(b==30){ // real number: skip until terminator
                q++;while(q<ti[1]-ti[0]){int bb=u8(ti[0]+q);q++;if((bb&0x0f)==0xf||(bb>>>4)==0xf)break;}
            } else q++;
        }
        int charsetOff=(int)(ops.containsKey(15)?ops.get(15):0);
        int csOff=(int)(ops.containsKey(17)?ops.get(17):0);
        int ngid=u16(F.cff+csOff);
        F.charStrings=idx(F.cff+csOff);
        F.csBytes=new byte[ngid][];
        // CharStrings INDEX data: each entry bytes
        {
            int start=F.charStrings[0];
            int offBase=F.cff+csOff+3; // after count(2)+offSize(1)
            int os=u8(F.cff+csOff+2);
            for(int i=0;i<ngid;i++){
                int a=(int)readOff(offBase+i*os,os), b=(int)readOff(offBase+(i+1)*os,os);
                F.csBytes[i]=Arrays.copyOfRange(d,start+a-1,start+b-1);
            }
        }
        // charset: gid->SID/CID (only need count alignment; use fmt 0/1/2)
        F.charsetCid=new int[ngid];
        if(charsetOff>0){
            int cp=F.cff+charsetOff;int fmt=u8(cp++);
            if(fmt==0){for(int i=1;i<ngid;i++){F.charsetCid[i]=u16(cp);cp+=2;}}
            else if(fmt==1){int i=1;while(i<ngid){int first=u16(cp);cp+=2;int cnt=u8(cp++);for(int j=0;j<=cnt&&i<ngid;j++,i++)F.charsetCid[i]=first+j;}}
            else if(fmt==2){int i=1;while(i<ngid){int first=u16(cp);cp+=2;int cnt=u16(cp);cp+=2;for(int j=0;j<=cnt&&i<ngid;j++,i++)F.charsetCid[i]=first+j;}}
        }
        // ---- cmap: unicode -> gid (format 4 / 12) ----
        int nsub=u16(F.cmap+2);int best=-1,bestFmt=-1;
        for(int i=0;i<nsub;i++){
            int sp=F.cmap+4+i*8;int plat=u16(sp),enc=u16(sp+2),sub=(int)u32(sp+4);
            int fmt=u16(F.cmap+sub);
            if((plat==3&&(enc==1||enc==10))||plat==0){if(fmt==12||fmt==4){best=F.cmap+sub;bestFmt=fmt;}}
        }
        if(bestFmt==12){
            int groups=(int)u32(best+12);
            for(int g=0;g<groups;g++){
                int gp=best+16+g*12;long lo=u32(gp),hi=u32(gp+4),gid=u32(gp+8);
                for(long c=lo;c<=hi&&c-lo<200000;c++)if(gid+c-lo>0&&gid+c-lo<ngid)F.unicodeToGid.put((int)c,(int)(gid+c-lo));
            }
        } else if(bestFmt==4){
            int segX2=u16(best+6),seg=segX2/2;
            int eb=best+14,sb=eb+segX2+2,db=sb+segX2,rb=db+segX2;
            for(int s=0;s<seg;s++){
                int end=u16(eb+s*2),start=u16(sb+s*2),delta=u16(db+s*2),ro=u16(rb+s*2);
                for(int c=start;c<=end;c++){
                    if(c==0xffff)continue;int gid;
                    if(ro==0)gid=(c+delta)&65535;
                    else{int ad=rb+s*2+ro+(c-start)*2;if(ad+1>=d.length)continue;gid=u16(ad);if(gid!=0)gid=(gid+delta)&65535;}
                    if(gid>0&&gid<ngid)F.unicodeToGid.put(c,gid);
                }
            }
        }
        return F;
    }

    static int[] idx(int p){
        int cnt=u16(p);if(cnt==0)return new int[]{p+2,p+2,p+2};
        int os=u8(p+2),off=p+3;
        int first=(int)readOff(off,os),start=off+(cnt+1)*os,last=(int)readOff(off+cnt*os,os);
        return new int[]{start+first-1,start+last-1,start+last-1};
    }
    static long readOff(int p,int s){long v=0;for(int i=0;i<s;i++)v=(v<<8)|u8(p+i);return v;}

    /** 归一化 charstring 指纹：直接用字节序列的 Base64（同源字体同一字字节一致）。 */
    static String fp(byte[] b){return Base64.getEncoder().encodeToString(b);}

    public static void main(String[] args)throws Exception{
        Font obf=parse(args[0]);   // 混淆字体
        Font std=parse(args[1]);   // 标准思源黑体
        System.err.println("obf gids="+obf.csBytes.length+" std gids="+std.csBytes.length+" std cmap="+std.unicodeToGid.size());

        // 标准字体：charstring指纹 -> Unicode
        Map<String,Integer> fpToUni=new HashMap<String,Integer>();
        int dup=0;
        for(Map.Entry<Integer,Integer> e:std.unicodeToGid.entrySet()){
            int gid=e.getValue();if(gid>=std.csBytes.length)continue;
            String f=fp(std.csBytes[gid]);
            if(!fpToUni.containsKey(f))fpToUni.put(f,e.getKey());else dup++;
        }
        System.err.println("std fingerprints="+fpToParse(fpToUni.size())+" dup="+dup);

        // 混淆字体 cmap: PUA -> gid
        Map<Integer,Integer> puaToGid=new HashMap<Integer,Integer>();
        for(Map.Entry<Integer,Integer> e:obf.unicodeToGid.entrySet()){
            int cp=e.getKey();if(cp>=0xE000&&cp<=0xF8FF)puaToGid.put(cp,e.getValue());
        }
        System.err.println("PUA glyphs="+puaToGid.size());

        // 匹配：PUA -> Unicode
        PrintWriter pw=new PrintWriter(new OutputStreamWriter(new FileOutputStream(args[2]),"UTF-8"));
        int matched=0,unmatched=0;
        for(Map.Entry<Integer,Integer> e:puaToGid.entrySet()){
            int gid=e.getValue();if(gid>=obf.csBytes.length)continue;
            String f=fp(obf.csBytes[gid]);
            Integer uni=fpToUni.get(f);
            if(uni!=null){pw.printf("%04X\t%04X\t%s%n",e.getKey(),uni,new String(Character.toChars(uni)));matched++;}
            else{unmatched++;}
        }
        pw.close();
        System.out.println("MATCHED="+matched+" UNMATCHED="+unmatched);
    }
    static String fpToParse(int n){return ""+n;}
}
