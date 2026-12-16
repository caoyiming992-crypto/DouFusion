# Keep names used outside app bytecode by LSPosed and the resource snapshot codec.
-keep class com.xposed.douyinhelper.MainHook { public *; }
-keep class com.hhst.dydownloader.model.ResourceItem { *; }
-keep enum com.hhst.dydownloader.model.Platform { *; }
-keep enum com.hhst.dydownloader.model.CardType { *; }
