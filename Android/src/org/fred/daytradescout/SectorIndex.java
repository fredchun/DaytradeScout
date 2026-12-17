package org.fred.daytradescout;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import org.json.*;

/** Read-only CapitalRada handoff. Sector order is the published snapshot order.
 * Unknown symbols stay explicitly unclassified. Never infer classification from a name.
 */
final class SectorIndex {
    private static final String DIR="/storage/emulated/0/Documents/DaFuGui/";
    static final String UNKNOWN="未分類";
    private final Map<String,String> map=new HashMap<>();
    private final Map<String,Integer> ranks=new LinkedHashMap<>();
    String asof="",source="";
    static String code(String s){int i=s.indexOf('.');return i<0?s:s.substring(0,i);}
    static SectorIndex load(){
        SectorIndex x=new SectorIndex();
        File f=new File(DIR,"CapitalRada_Handoff.json");
        try{
            if(f.isFile()&&f.length()>0&&f.length()<=512*1024){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try(InputStream in=new FileInputStream(f)){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){out.write(b,0,n);if(out.size()>512*1024)throw new IOException("snapshot too large");}}
                JSONObject root=new JSONObject(out.toString("UTF-8"));
                if("capitalrada.handoff.v1".equals(root.optString("schema"))){
                    x.asof=root.optString("asof");x.source="CapitalRada";
                    JSONArray sectors=root.getJSONArray("sectors");
                    for(int i=0;i<sectors.length();i++){
                        JSONObject s=sectors.getJSONObject(i);String name=s.optString("theme").trim();
                        if(name.isEmpty())continue;x.ranks.putIfAbsent(name,x.ranks.size());
                        JSONArray leaders=s.optJSONArray("leaders");if(leaders==null)continue;
                        for(int j=0;j<leaders.length();j++){JSONObject row=leaders.optJSONObject(j);if(row==null)continue;String code=code(row.optString("code"));if(code.matches("[0-9]{4,6}"))x.map.putIfAbsent(code,name);}
                    }
                }
            }
        }catch(Exception ignored){}
        // Only use an explicitly named classification column if it actually exists.
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(DIR+"DaFuGui_Mobile.sqlite",null,SQLiteDatabase.OPEN_READONLY)){
            String field=null;
            try(Cursor c=db.rawQuery("PRAGMA table_info(stocks)",null)){while(c.moveToNext()){String n=c.getString(1);if(n.equals("sector")||n.equals("industry")){field=n;if(n.equals("sector"))break;}}}
            if(field!=null)try(Cursor c=db.rawQuery("SELECT code,"+field+" FROM stocks ORDER BY code",null)){
                while(c.moveToNext()){String name=c.getString(1),code=c.getString(0);if(code==null||name==null||name.trim().isEmpty())continue;
                    name=name.trim();x.map.putIfAbsent(code(code),name);}
                if(x.source.isEmpty())x.source="stocks."+field;
            }
        }catch(Exception ignored){}
        return x;
    }
    String sector(String symbol){return map.getOrDefault(code(symbol),UNKNOWN);}
    String frozen(JSONObject original,String symbol){JSONObject m=original==null?null:original.optJSONObject("metrics");String s=m==null?"":m.optString("sector","");return s.isEmpty()?sector(symbol):s;}
    int compare(String a,String b){
        if(a.equals(b))return 0;if(a.equals(UNKNOWN))return 1;if(b.equals(UNKNOWN))return -1;
        int c=Integer.compare(ranks.getOrDefault(a,Integer.MAX_VALUE),ranks.getOrDefault(b,Integer.MAX_VALUE));return c!=0?c:a.compareTo(b);
    }
}
