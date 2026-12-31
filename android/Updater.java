package dev.turtle.cam;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Arrays;
import org.json.*;

/** One read-only URI, granted only to the Android installer. */
public final class Updater extends ContentProvider {
    private static final String MIME="application/vnd.android.package-archive";
    private static final Uri APK=Uri.parse("content://dev.turtle.cam.updates/TurtleCam.apk");
    private static final String REPO="Crazy-Turtles/Turtlecam";
    private static File file(Context c){return new File(c.getCacheDir(),"update.apk");}
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){return APK.equals(uri)?MIME:null;}
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!APK.equals(uri) || !"r".equals(mode))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(getContext()),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
        if(!APK.equals(uri))return null;
        MatrixCursor c=new MatrixCursor(columns==null?new String[]{"_display_name","_size"}:columns);
        MatrixCursor.RowBuilder row=c.newRow();
        for(String col:c.getColumnNames()){
            if("_display_name".equals(col))row.add("TurtleCam.apk");
            else if("_size".equals(col))row.add(file(getContext()).length());
            else row.add(null);
        }
        return c;
    }
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}

    private static void download(String url,OutputStream out,long limit)throws Exception{
        HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent","TurtleCam-Android");
        try{
            if(conn.getResponseCode()!=200 || !"https".equals(conn.getURL().getProtocol()))
                throw new IOException("GitHub HTTP "+conn.getResponseCode());
            try(InputStream in=conn.getInputStream()){
                byte[] buf=new byte[65536];
                for(int n;(n=in.read(buf))!=-1;){
                    if((limit-=n)<0)throw new IOException("Oversized asset");
                    out.write(buf,0,n);
                }
            }
        }finally{conn.disconnect();}
    }
    static void check(Capture host){
        android.net.ConnectivityManager cm=host.getSystemService(android.net.ConnectivityManager.class);
        if(cm.getActiveNetwork()==null){
            Log.i("TurtleCam","Update check deferred while offline");
            return;
        }
        host.checkedUpdates=true;
        new Thread(()->{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try{fetch(host);}catch(Exception e){Log.w("TurtleCam","Update check skipped",e);}
        },"ReleaseCheck").start();
    }
    private static synchronized void fetch(Capture host)throws Exception{
        PackageManager pm=host.getPackageManager();
        PackageInfo installed=pm.getPackageInfo(host.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        download("https://api.github.com/repos/"+REPO+"/releases/latest",data,1024*1024);
        JSONObject release=new JSONObject(data.toString("UTF-8"));
        String tag=release.getString("tag_name");
        if(release.optBoolean("draft") || release.optBoolean("prerelease") || !tag.matches("v[0-9]+[.][0-9]+[.][0-9]+"))return;
        String version=tag.substring(1);
        if(!newer(version,installed.versionName)){
            Log.i("TurtleCam","Update check current "+installed.versionName+" latest "+tag);
            if(version.equals(installed.versionName))file(host).delete();
            return;
        }
        String name="TurtleCam-"+version+"-"+Build.SUPPORTED_ABIS[0]+".apk";
        JSONArray assets=release.getJSONArray("assets");
        for(int i=0;i<assets.length();i++){
            JSONObject asset=assets.getJSONObject(i);
            if(!name.equals(asset.getString("name")))continue;
            long bytes=asset.getLong("size");
            String digest=asset.getString("digest");
            if(bytes<=0 || bytes>256L*1024*1024 || !digest.matches("sha256:[0-9a-f]{64}"))return;
            File temp=new File(host.getCacheDir(),"update.part");
            File apk=file(host);
            if(apk.length()!=bytes || !matches(apk,digest)){
                if(temp.getParentFile().getUsableSpace()<bytes+256L*1024*1024)return;
                try{
                    try(FileOutputStream out=new FileOutputStream(temp)){
                        download("https://github.com/"+REPO+"/releases/download/"+tag+"/"+name,out,bytes);
                    }
                    if(temp.length()!=bytes || !matches(temp,digest))throw new IOException("APK checksum mismatch");
                    java.nio.file.Files.move(temp.toPath(),apk.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                }finally{temp.delete();}
            }
            PackageInfo next=pm.getPackageArchiveInfo(apk.getPath(),PackageManager.GET_SIGNING_CERTIFICATES);
            if(next==null || !installed.packageName.equals(next.packageName) || !version.equals(next.versionName)
                || next.getLongVersionCode()<=installed.getLongVersionCode() || next.signingInfo==null
                || !Arrays.equals(installed.signingInfo.getApkContentsSigners(),next.signingInfo.getApkContentsSigners())){
                apk.delete();
                throw new IOException("Unexpected update identity");
            }
            host.runOnUiThread(()->host.updateReady(version));
            return;
        }
    }
    static boolean newer(String candidate,String current){
        boolean preview=current.contains("-preview.");
        if(preview)current=current.substring(0,current.indexOf("-preview."));
        String[] a=candidate.split("[.]"),b=current.split("[.]");
        if(a.length!=3 || b.length!=3)return false;
        for(int i=0;i<3;i++){
            int cmp=Integer.compare(Integer.parseInt(a[i]),Integer.parseInt(b[i]));
            if(cmp!=0)return cmp>0;
        }
        return preview;
    }
    private static boolean matches(File apk,String expected)throws Exception{
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(apk)){
            byte[] buf=new byte[65536];
            for(int n;(n=in.read(buf))!=-1;)hash.update(buf,0,n);
        }
        StringBuilder text=new StringBuilder("sha256:");
        for(byte b:hash.digest())text.append(String.format("%02x",b&255));
        return expected.equals(text.toString());
    }
    static void prompt(Capture host,String version){
        new AlertDialog.Builder(host).setTitle("TurtleCam "+version+" is ready")
            .setMessage("Downloaded from GitHub and verified. Android will ask you to confirm installation.")
            .setNegativeButton("Later",null).setPositiveButton("Install",(d,w)->install(host)).show();
    }
    static void install(Capture host){
        if(!host.canUpdate())return;
        try{
            if(!host.getPackageManager().canRequestPackageInstalls()){
                host.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:"+host.getPackageName())),931);
                return;
            }
            host.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(APK,MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(RuntimeException e){
            android.widget.Toast.makeText(host,"Android installer unavailable",android.widget.Toast.LENGTH_LONG).show();
        }
    }
}
