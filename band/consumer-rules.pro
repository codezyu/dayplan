-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-assumenosideeffects class org.slf4j.Logger {
    public void debug(...);
    public void info(...);
    public void warn(...);
    public void error(...);
    public void trace(...);
}
