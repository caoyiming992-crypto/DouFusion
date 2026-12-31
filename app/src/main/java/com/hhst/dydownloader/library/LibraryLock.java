package com.hhst.dydownloader.library;

import android.app.*;
import android.hardware.biometrics.*;
import android.os.CancellationSignal;
import android.view.*;
import io.flutter.plugin.common.MethodChannel;
import com.hhst.dydownloader.fusion.BridgeRecovery;

/** Device authentication gates app UI only. No effect on the background download bridge. */
public final class LibraryLock {
  private static final int AUTH=BiometricManager.Authenticators.BIOMETRIC_STRONG|BiometricManager.Authenticators.DEVICE_CREDENTIAL;
  private static volatile boolean unlocked;
  static boolean blocked(android.content.Context c){
    return !unlocked&&PreviewJob.prefs(c).getBoolean("libraryLock",false);
  }
  static boolean localConsent(android.content.Context c){
    return PreviewJob.prefs(c).getBoolean("lockedDevice",false);
  }
  static boolean newLocal(android.content.Context c){
    // df_mode is authoritative. The pre-upgrade preference can disagree.
    return localConsent(c)&& !c.getSystemService(KeyguardManager.class).isDeviceLocked();
  }
  private static java.lang.ref.WeakReference<Activity> authenticating=new java.lang.ref.WeakReference<>(null);
  private static boolean protectedPage(Activity a){return !(a instanceof BridgeRecovery);}
  private static boolean enabled(Activity a){return PreviewJob.prefs(a).getBoolean("libraryLock",false);}
  public static void preStart(Activity a){
    if(!protectedPage(a))return;
    a.setRecentsScreenshotEnabled(false);
    if(enabled(a)){
      a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
      if(!unlocked)a.findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
    }
  }
  public static void background(){unlocked=false;}
  public static void resumed(Activity a){
    if(!protectedPage(a)||!enabled(a))return;
    if(unlocked){a.findViewById(android.R.id.content).setVisibility(View.VISIBLE);return;}
    if(authenticating.get()!=a)prompt(a,null,false);
  }
  static void configure(Activity a,boolean value,MethodChannel.Result result){
    if(!a.getSystemService(KeyguardManager.class).isDeviceSecure()){
      result.error("lock","请先设置系统锁屏凭据",null);return;
    }
    prompt(a,result,value);
  }
  private static void prompt(Activity a,MethodChannel.Result result,boolean value){
    authenticating=new java.lang.ref.WeakReference<>(a);
    new BiometricPrompt.Builder(a).setTitle("验证身份 · DouFusion")
      .setAllowedAuthenticators(AUTH).build().authenticate(new CancellationSignal(),a.getMainExecutor(),
       callback(a,result,value));
  }
  private static BiometricPrompt.AuthenticationCallback callback(Activity a,MethodChannel.Result result,boolean value){
    // Two challenges on the same Activity are distinct requests. A late
    // cancellation or success must never be applied to the replacement.
    final var owner=authenticating;
    return new BiometricPrompt.AuthenticationCallback(){
        @Override public void onAuthenticationError(int code,CharSequence msg){
          if(owner!=authenticating||owner.get()!=a)return;
          owner.clear();
          if(result!=null)result.error("lock","身份验证未完成",null);
          else if(!a.isDestroyed())a.finishAndRemoveTask();
        }
        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult auth){
          if(owner!=authenticating||owner.get()!=a||a.isFinishing()||a.isDestroyed())return;
          owner.clear();
          unlocked=true;
          if(a instanceof MediaLibraryActivity library){
            AnalysisJob.reconcile(a);PreviewJob.resume(a);library.finishExport();
          }
          if(result!=null){
            if(value)a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            var c=a.getApplicationContext();
            new Thread(()->{
              try{
                boolean done=value?ReplyVault.enableLock(c):ReplyVault.revokeLock(c);
                a.getMainExecutor().execute(()->{
                  if(!done){result.error("lock","媒体库锁状态未能保存，请重新核对",null);return;}
                  if(!value&&!a.isDestroyed())a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                  result.success(true);
                });
              }catch(android.database.sqlite.SQLiteException failure){
                a.getMainExecutor().execute(()->result.error("lock","无法同步媒体库锁，暂时保持遮蔽",null));
              }
            },"df-library-lock").start();
          }
          a.findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        }
       };
  }
  public static void destroyed(Activity a){if(authenticating.get()==a)authenticating.clear();}
}
