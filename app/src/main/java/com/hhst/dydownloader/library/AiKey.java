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

  private static SecretKey get(KeyStore store,String name,boolean create)throws java.security.GeneralSecurityException{
    SecretKey key=(SecretKey)store.getKey(name,null);
    if(key==null&&create){
      var gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
      gen.init(new KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
          .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
      key=gen.generateKey();
    }
    return key;
  }
  // Independent from both service credentials. A record cannot be rebound to another work.
  static synchronized byte[] reply(byte[] data,String binding,boolean seal)throws java.security.GeneralSecurityException,java.io.IOException{
    KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
    var key=get(store,"df-replies-v1",seal);
    var cipher=Cipher.getInstance("AES/GCM/NoPadding");
    if(seal)cipher.init(Cipher.ENCRYPT_MODE,key);
    else cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,data,0,12));
    cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
    if(!seal)return cipher.doFinal(data,12,data.length-12);
    var iv=cipher.getIV();
    if(iv.length!=12)throw new java.security.InvalidAlgorithmParameterException();
    var result=new byte[12+cipher.getOutputSize(data.length)];
    System.arraycopy(iv,0,result,0,12);
    cipher.doFinal(data,0,data.length,result,12);
    return result;
  }
  static boolean valid(String input){return input.matches("[!-~]{12,512}");}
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
      SecretKey key=get(store,NAME,replacement!=null);
      Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
      if(replacement!=null){
        if(!valid(replacement))throw new IllegalArgumentException();
        aes.init(Cipher.ENCRYPT_MODE,key);
        var b=Base64.getEncoder();
        String sealed=b.encodeToString(aes.getIV())+"."+b.encodeToString(aes.doFinal(replacement.getBytes(StandardCharsets.UTF_8)));
        if(!prefs.edit().putString("sealed",sealed).putString("grant",java.util.UUID.randomUUID().toString()).commit())throw new java.io.IOException();
        return "";
      }
      var parts=prefs.getString("sealed","").split("\\.");
      var b=Base64.getDecoder();
      aes.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,b.decode(parts[0])));
      return new String(aes.doFinal(b.decode(parts[1])),StandardCharsets.UTF_8);
    }catch(Exception failure){throw new IllegalStateException("密钥不可用，请重新填写");}
  }
}
