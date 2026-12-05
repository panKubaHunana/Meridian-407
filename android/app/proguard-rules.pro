# Most mezi Meridianem (JavaScript) a Androidem: metody volané z JS se nesmí přejmenovat.
-keepclassmembers class cz.kuba.meridian.Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
