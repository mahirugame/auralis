# Auralis R8 / ProGuard keep rules (0.5-beta+)
# 全機能維持を前提に、リフレクション・JNI・Manifest登録コンポーネントのみ最小限保持する。

# 1. Manifest 登録コンポーネント（check_apk.sh の Admin dex 検証含む）
-keep class app.auralis.MainActivity { *; }
-keep class app.auralis.Admin { *; }
-keep class app.auralis.ResumeReceiver { *; }
-keep class app.auralis.InstallReceiver { *; }
-keep class app.auralis.NotificationDismissReceiver { *; }
-keep class app.auralis.PlaybackService { *; }
-keep class app.auralis.UpdateService { *; }

# 2. Shizuku 連携 & リフレクション呼び出し
#    参照箇所: Updater.kt:113, Library.kt:398, Library.kt:415
#    Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class)
-keep class rikka.shizuku.ShizukuProvider { *; }
-keep class rikka.shizuku.Shizuku {
    public static ** newProcess(java.lang.String[], java.lang.String[], java.lang.String);
    private static ** newProcess(java.lang.String[], java.lang.String[], java.lang.String);
    public static *;
}
-keep interface rikka.shizuku.** { *; }
-keep interface moe.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# 3. 自作 JNI（app/src/main/cpp/usb.c: Java_app_auralis_Usb_*）
-keep class app.auralis.Usb {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# 4. FFmpegKit (JamaisMagic 6.1.4 / LGPL-3.0)
#    参照箇所: DsdSource.kt:125, Screens21.kt:92（FFmpegKit.executeWithArguments）
#    ネイティブ側からのコールバック・クラス参照を保護
-keep class com.arthenica.ffmpegkit.** { *; }
-dontwarn com.arthenica.ffmpegkit.**

# 5. Media3 / Compose / org.json / クラッシュ解析用スタックトレース
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.**
