package ir.motioncam;

import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

final class PanelApi {
    final String origin;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
    private String csrf;
    PanelApi(String address) throws Exception {
        URI uri = new URI(address.trim());
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/"))) throw new IOException("آدرس اصلی سرور را وارد کنید.");
        origin = uri.getScheme()+"://"+uri.getRawAuthority();
    }
    static class Failure extends IOException {
        final int status;
        Failure(int code,String message){super(message);status=code;}
    }
    byte[] exchange(String path,InputStream body,long length,String type,OutputStream destination) throws Exception {
        URI uri=new URI(origin+path);
        HttpURLConnection con=(HttpURLConnection)uri.toURL().openConnection();
        try {
            con.setInstanceFollowRedirects(false); con.setUseCaches(false);
            con.setConnectTimeout(10000); con.setReadTimeout(30000);
            for(Map.Entry<String,List<String>> entry:cookies.get(uri,Collections.emptyMap()).entrySet())
                for(String value:entry.getValue())con.addRequestProperty(entry.getKey(),value);
            if(body!=null){
                con.setRequestMethod("POST"); con.setDoOutput(true);
                con.setRequestProperty("X-CSRF-TOKEN",csrf); con.setRequestProperty("Content-Type",type);
                if(length>=0)con.setFixedLengthStreamingMode(length);else con.setChunkedStreamingMode(32768);
                try(OutputStream out=con.getOutputStream()){copy(body,out);}
            }
            int code=con.getResponseCode(); cookies.put(uri,con.getHeaderFields());
            if(code<200||code>=300){
                String error="خطای سرور: "+code;
                try(InputStream input=con.getErrorStream()){
                    ByteArrayOutputStream buffer=new ByteArrayOutputStream();copy(input,buffer);
                    error=new JSONObject(buffer.toString("UTF-8")).optString("error",error);
                }catch(Exception ignored){}
                throw new Failure(code,error);
            }
            ByteArrayOutputStream buffer=new ByteArrayOutputStream();
            try(InputStream input=con.getInputStream()){copy(input,destination==null?buffer:destination);}
            return buffer.toByteArray();
        }finally{con.disconnect();}
    }
    static void copy(InputStream input,OutputStream output)throws IOException{
        byte[] block=new byte[32768];int count;
        while((count=input.read(block))!=-1)output.write(block,0,count);
    }
    String json(String path,JSONObject payload)throws Exception{
        byte[] bytes=payload==null?null:payload.toString().getBytes(StandardCharsets.UTF_8);
        return new String(exchange(path,bytes==null?null:new ByteArrayInputStream(bytes),bytes==null?0:bytes.length,"application/json",null),StandardCharsets.UTF_8);
    }
    void token()throws Exception{csrfInfo();}
    JSONObject csrfInfo()throws Exception{
        JSONObject info=new JSONObject(json("/api/csrf",null));
        csrf=info.getString("token");
        return info;
    }
    static JSONObject fields(Object... pairs){
        JSONObject object=new JSONObject();
        try{for(int index=0;index<pairs.length;index+=2)object.put((String)pairs[index],pairs[index+1]);}
        catch(JSONException error){throw new IllegalArgumentException(error);}
        return object;
    }
}
