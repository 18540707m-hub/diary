package tech.alliluya.diary;

import android.app.Activity;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Bundle;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;

public final class DiaryDiagnosticsActivity extends Activity {
    private static final String TARGET="tech.alliluya.diary";
    private static final long RELEASE_VERSION=8;
    private LinearLayout body;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        render();
    }
    private int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private void line(String value,int size,boolean bold){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);
        t.setTextColor(0xff20382b);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        t.setPadding(0,dp(8),0,dp(8));body.addView(t);
    }
    private long version(PackageInfo p){return Build.VERSION.SDK_INT>=28?p.getLongVersionCode():p.versionCode;}
    @SuppressWarnings("deprecation")
    private PackageInfo info(String name)throws Exception{
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        return getPackageManager().getPackageInfo(name,flags);
    }
    @SuppressWarnings("deprecation")
    private Signature[] current(PackageInfo p){
        if(Build.VERSION.SDK_INT>=28 && p.signingInfo!=null)return p.signingInfo.getApkContentsSigners();
        return p.signatures;
    }
    private String[] fingerprints(Signature[] signatures)throws Exception{
        if(signatures==null||signatures.length==0)throw new IllegalStateException("No signing certificate");
        String[] hashes=new String[signatures.length];
        for(int i=0;i<signatures.length;i++){
            byte[] d=MessageDigest.getInstance("SHA-256").digest(signatures[i].toByteArray());
            StringBuilder s=new StringBuilder();
            for(byte b:d)s.append(String.format(Locale.ROOT,"%02X",b&255));
            hashes[i]=s.toString();
        }
        Arrays.sort(hashes);return hashes;
    }
    private String shortHash(String[] hashes){return hashes[0].substring(0,16);}
    private void render(){
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(0xfff4f1eb);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(22),dp(24),dp(22),dp(24));scroll.addView(body);setContentView(scroll);
        line("Diary Install Check",26,true);
        line("This separate app checks package versions and signing certificates only. It does not read your diary or change its storage.",16,false);
        try{
            PackageInfo self=info(getPackageName());
            String[] own=fingerprints(current(self));
            line("Release signer: "+shortHash(own),14,false);
            PackageInfo installed=info(TARGET);
            String[] other=fingerprints(current(installed));
            line("Installed Diary: "+installed.versionName+" (code "+version(installed)+")",16,true);
            line("Installed signer: "+shortHash(other),14,false);
            if(Arrays.equals(own,other)){
                line("Signing certificates match",20,true);
                if(version(installed)>RELEASE_VERSION)
                    line("The proposed 1.1.5 update has a lower version code. A newer build is needed.",16,false);
                else line("The signer matches. If installation still fails, the exact Android installer error is needed to identify the remaining cause.",16,false);
            }else{
                line("Signing certificates differ",20,true);
                line("This release cannot normally update the installed Diary. Keep the installed app and its data. Recovery needs the original signing key or an existing usable backup.",16,false);
            }
            if(version(installed)==RELEASE_VERSION)
                line("The installed version already has the proposed version code.",15,false);
        }catch(PackageManager.NameNotFoundException e){
            line("Installed Diary not found",20,true);
            line("The expected package is not visible on this Android user profile. No data was changed.",16,false);
        }catch(Exception e){
            line("Check unavailable: "+e.getClass().getSimpleName(),18,true);
        }
        line("Do not uninstall Diary or clear its storage.",16,true);
        Button retry=new Button(this);retry.setText("Check again");
        retry.setOnClickListener(v->render());
        body.addView(retry,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    }
}
