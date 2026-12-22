package com.hhst.dydownloader.library;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Private app storage, non-exportable Android Keystore key. Never sent back to Flutter. */
final class AiKey {

  static synchronized String access(SharedPreferences prefs,boolean deep,String replacement){
    String NAME=deep?"df-vision-ds":"df-vision-1";
    try{
      KeyStore store=KeyStore.getInstance("AndroidKeyStore");
      store.load(null);
      if("".equals(replacement)){
        store.deleteEntry(NAME);
        if(!prefs.edit().remove("sealed").commit())throw new java.io.IOException();
        return "";
      }
      SecretKey key=(SecretKey)store.getKey(NAME,null);
      Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
      if(replacement!=null){
        if(!replacement.matches("[!-~]{12,512}"))throw new IllegalArgumentException();
        if(key==null){
          var gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
          gen.init(new KeyGenParameterSpec.Builder(NAME,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
          key=gen.generateKey();
        }
        aes.init(Cipher.ENCRYPT_MODE,key);
        var b=Base64.getEncoder();
        String sealed=b.encodeToString(aes.getIV())+"."+b.encodeToString(aes.doFinal(replacement.getBytes(StandardCharsets.UTF_8)));
        if(!prefs.edit().putString("sealed",sealed).commit())throw new java.io.IOException();
        return "";
      }
      var parts=prefs.getString("sealed","").split("\\.");
      var b=Base64.getDecoder();
      aes.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,b.decode(parts[0])));
      return new String(aes.doFinal(b.decode(parts[1])),StandardCharsets.UTF_8);
    }catch(Exception failure){throw new IllegalStateException("密钥不可用，请重新填写");}
  }
}