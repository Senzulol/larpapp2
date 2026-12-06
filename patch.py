import re
p = 'android/app/src/main/AndroidManifest.xml'
s = open(p).read()
perm = '''<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"/>
    '''
svc = '''<service android:name=".OverlayService" android:exported="false" android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="floating overlays"/>
        </service>
    '''
s = s.replace('<application', perm + '<application', 1).replace('</application>', svc + '</application>', 1)
open(p, 'w').write(s)
p = 'android/app/src/main/res/values/styles.xml'
s = open(p).read()
s = s.replace('@drawable/splash', '@android:color/black')
if 'Theme.SplashScreen' in s:
    s = re.sub(r'(<style name="AppTheme.NoActionBarLaunch"[^>]*>)', r'\1\n        <item name="windowSplashScreenBackground">#000000</item>', s, count=1)
open(p, 'w').write(s)
